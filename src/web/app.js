(() => {
  const state = {
    token: localStorage.getItem('qltk_cloud_token') || '',
    requiresAuth: false,
    view: 'play',
    nodes: [],
    selectedNodeId: localStorage.getItem('qltk_cloud_node') || '',
    slotsByNode: new Map(), // nodeId -> [tabId...]
    activeSlot: 1,
    zoom: 'fit',
    mode: 'smooth',
    resW: 240,
    resH: 320,
    customCardScale: new Map(),
    overview: null,
    accounts: [],
    servers: [],
    proxies: [],
    tabProxyMap: {},
    statsData: null,
    wsMap: new Map(), // `${nodeId}:${tabId}` -> { ws, canvas, ctx, frameW, frameH, drawing }
    uploadTargetSlot: null
  };

  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));

  function toast(msg) {
    const el = $('#toast');
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toast._t);
    toast._t = setTimeout(() => el.classList.add('hidden'), 3200);
  }

  function fmtNum(v) {
    return (v === null || v === undefined || v === '') ? '—' : Number(v).toLocaleString('vi-VN');
  }

  function foldVi(s) {
    return (s || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/đ/g, 'd').replace(/Đ/g, 'd').toLowerCase();
  }

  function nodeUrl(subPath) {
    return `/api/nodes/${encodeURIComponent(state.selectedNodeId)}${subPath}`;
  }

  async function api(url, opts = {}) {
    const headers = Object.assign({}, opts.headers || {});
    if (state.token) headers['X-QLTK-Token'] = state.token;
    if (opts.json !== undefined) {
      headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(opts.json);
    }
    const res = await fetch(url, Object.assign({}, opts, { headers }));
    if (res.status === 401) {
      showLogin();
      throw new Error('Vui lòng đăng nhập');
    }
    const data = await res.json();
    if (!res.ok || data.ok === false) throw new Error(data.error || ('HTTP ' + res.status));
    return data;
  }

  // ==================== Auth ====================
  function showLogin() {
    $('#loginOverlay').classList.remove('hidden');
    setTimeout(() => $('#loginPassInput').focus(), 50);
  }

  async function doLogin() {
    const password = $('#loginPassInput').value;
    $('#loginError').textContent = '';
    try {
      const res = await fetch('/api/auth/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ password })
      });
      const data = await res.json();
      if (!res.ok || !data.ok) {
        $('#loginError').textContent = data.error || 'Sai mật khẩu';
        return;
      }
      state.token = data.token;
      localStorage.setItem('qltk_cloud_token', data.token);
      $('#loginOverlay').classList.add('hidden');
      $('#btnLogout').classList.remove('hidden');
      bootApp();
    } catch (e) {
      $('#loginError').textContent = 'Không kết nối được Hub.';
    }
  }

  $('#btnLoginSubmit').addEventListener('click', doLogin);
  $('#loginPassInput').addEventListener('keydown', (e) => { if (e.key === 'Enter') doLogin(); });
  $('#btnLogout').addEventListener('click', () => {
    state.token = '';
    localStorage.removeItem('qltk_cloud_token');
    closeAllWs();
    showLogin();
  });

  // ==================== Navigation ====================
  $$('.nav-item').forEach((btn) => {
    btn.addEventListener('click', () => {
      const v = btn.dataset.view;
      state.view = v;
      $$('.nav-item').forEach((b) => b.classList.toggle('active', b === btn));
      $$('.view').forEach((sec) => sec.classList.toggle('active', sec.id === 'view-' + v));
      refreshCurrentView();
    });
  });

  function refreshCurrentView() {
    if (state.view === 'play') refreshSelectedNodeOverview(true);
    if (state.view === 'accounts') loadAccountsView();
    if (state.view === 'proxies') loadProxiesView();
    if (state.view === 'jars') loadJarsAndSettings();
    if (state.view === 'stats') loadUnifiedStats(false);
    if (state.view === 'items') loadUnifiedStats(true);
  }

  // ==================== Nodes Switcher ====================
  function getNodeSlots(nodeId) {
    if (!state.slotsByNode.has(nodeId)) state.slotsByNode.set(nodeId, [1]);
    return state.slotsByNode.get(nodeId);
  }

  async function refreshNodes() {
    try {
      const data = await api('/api/nodes');
      state.nodes = data.nodes || [];
      $('#hubDot').className = 'dot-live';
      const onlineCount = state.nodes.filter((n) => n.online).length;
      $('#hubStatusText').textContent = `Hub Online · ${onlineCount}/${state.nodes.length} máy`;

      // Auto-select first online node if none selected
      if (!state.selectedNodeId || !state.nodes.some((n) => n.nodeId === state.selectedNodeId)) {
        const firstOnline = state.nodes.find((n) => n.online) || state.nodes[0];
        if (firstOnline) {
          state.selectedNodeId = firstOnline.nodeId;
          localStorage.setItem('qltk_cloud_node', state.selectedNodeId);
        }
      }
      renderNodeList();
      syncNodeFilterDropdowns();
    } catch {
      $('#hubDot').className = 'dot-off';
      $('#hubStatusText').textContent = 'Mất kết nối Hub';
    }
  }

  function renderNodeList() {
    const el = $('#nodeList');
    if (state.nodes.length === 0) {
      el.innerHTML = '<div class="node-empty">Chưa có máy Agent nào kết nối.</div>';
      $('#activeNodeBanner').textContent = 'Chưa có máy';
      return;
    }
    el.innerHTML = '';
    for (const n of state.nodes) {
      const isLinux = (n.os || '').toLowerCase().includes('linux');
      const icon = isLinux ? '🐧' : '🪟';
      const btn = document.createElement('button');
      btn.className = 'node-btn' + (n.nodeId === state.selectedNodeId ? ' active' : '') + (n.online ? '' : ' offline');
      btn.innerHTML = `
        <div class="node-top">
          <span class="${n.online ? 'dot-live' : 'dot-off'}"></span>
          <span>${icon} ${n.label}</span>
        </div>
        <div class="node-meta">
          <span>${n.runningTabs || 0} tab · CPU ${n.cpuPercent ?? 0}%</span>
          <span>${n.usedGb ?? 0}/${n.totalGb ?? 0}G</span>
        </div>
      `;
      btn.addEventListener('click', () => {
        if (state.selectedNodeId === n.nodeId) return;
        closeAllWs();
        state.selectedNodeId = n.nodeId;
        state.overview = null;
        localStorage.setItem('qltk_cloud_node', n.nodeId);
        renderNodeList();
        refreshCurrentView();
      });
      el.appendChild(btn);
    }
    const cur = state.nodes.find((n) => n.nodeId === state.selectedNodeId);
    $('#activeNodeBanner').textContent = cur ? `${cur.online ? '●' : '○'} ${cur.label}` : 'Chưa chọn máy';
  }

  function syncNodeFilterDropdowns() {
    for (const id of ['#statsNodeFilter', '#fItemNode']) {
      const sel = $(id);
      if (!sel) continue;
      const prev = sel.value || 'all';
      sel.innerHTML = '<option value="all">🌐 Tất cả máy (Gộp)</option>'
        + state.nodes.map((n) => `<option value="${n.nodeId}">${n.label}</option>`).join('');
      sel.value = Array.from(sel.options).some((o) => o.value === prev) ? prev : 'all';
    }
  }

  // ==================== Play Toolbar ====================
  async function applyResolution(w, h) {
    if (!state.selectedNodeId) return toast('Chưa chọn máy');
    w = Math.max(120, Math.min(1280, Math.round(w || 240)));
    h = Math.max(120, Math.min(1280, Math.round(h || 320)));
    state.resW = w;
    state.resH = h;
    $('#customW').value = String(w);
    $('#customH').value = String(h);
    const key = `${w}x${h}`;
    $('#resSelect').value = Array.from($('#resSelect').options).some((o) => o.value === key) ? key : 'custom';
    try {
      await api(nodeUrl('/settings'), { method: 'POST', json: { tabWidth: w, tabHeight: h } });
      if ((state.overview?.tabs || []).length > 0) {
        await api(nodeUrl('/tabs/action'), { method: 'POST', json: { cmd: `RESIZE ${w} ${h}` } });
      }
      toast(`Đã áp dụng ${w}×${h} cho máy đang chọn`);
    } catch (err) {
      toast(err.message);
    }
    applySlotDimensions();
  }

  $('#resSelect').addEventListener('change', (e) => {
    if (e.target.value === 'custom') { $('#customW').focus(); return; }
    const [w, h] = e.target.value.split('x').map(Number);
    applyResolution(w, h);
  });
  $('#btnApplyRes').addEventListener('click', () => applyResolution(Number($('#customW').value), Number($('#customH').value)));

  $$('#zoomGroup .seg-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      $$('#zoomGroup .seg-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      state.zoom = btn.dataset.zoom;
      state.customCardScale.clear();
      applySlotDimensions();
    });
  });

  $$('#modeGroup .seg-btn').forEach((btn) => {
    btn.addEventListener('click', async () => {
      $$('#modeGroup .seg-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      state.mode = btn.dataset.mode;
      if (!state.selectedNodeId) return;
      try {
        await api(nodeUrl('/tabs/action'), { method: 'POST', json: { cmd: state.mode === 'eco' ? 'ECO_ON' : 'ECO_OFF' } });
        toast(state.mode === 'eco' ? 'Đã bật Treo nhẹ (tiết kiệm băng thông/CPU)' : 'Đã bật chế độ Mượt');
      } catch (err) { toast(err.message); }
    });
  });

  $('#btnToggleKeypad').addEventListener('click', () => {
    $('#keypadPanel').classList.toggle('hidden');
    $('#keypadTargetLabel').textContent = 'Ô ' + state.activeSlot;
  });
  $('#btnCloseKeypad').addEventListener('click', () => $('#keypadPanel').classList.add('hidden'));

  $('#btnAddSlot').addEventListener('click', () => {
    if (!state.selectedNodeId) return toast('Chưa có máy nào online');
    const slots = getNodeSlots(state.selectedNodeId);
    let next = 1;
    while (slots.includes(next)) next++;
    slots.push(next);
    state.activeSlot = next;
    renderSlots();
  });

  $('#btnSleepAll').addEventListener('click', async () => {
    if (!state.selectedNodeId) return;
    await api(nodeUrl('/tabs/action'), { method: 'POST', json: { cmd: 'SLEEP' } });
    toast('Đã gửi lệnh Ngủ cho tất cả tab trên máy này');
  });
  $('#btnWakeAll').addEventListener('click', async () => {
    if (!state.selectedNodeId) return;
    await api(nodeUrl('/tabs/action'), { method: 'POST', json: { cmd: 'WAKE' } });
    toast('Đã gửi lệnh Thức cho tất cả tab trên máy này');
  });
  $('#btnCloseAll').addEventListener('click', async () => {
    if (!state.selectedNodeId) return;
    if (!confirm('Đóng toàn bộ các tab đang chạy trên máy này?')) return;
    await api(nodeUrl('/tabs/stop'), { method: 'POST', json: { tab: 0 } });
    await refreshSelectedNodeOverview(true);
    toast('Đã đóng toàn bộ tab');
  });

  $('#btnSnapshot').addEventListener('click', () => {
    const rec = state.wsMap.get(`${state.selectedNodeId}:${state.activeSlot}`);
    if (!rec || !rec.canvas) return toast('Ô ' + state.activeSlot + ' chưa chạy game.');
    const a = document.createElement('a');
    a.download = `qltk_${state.selectedNodeId}_tab${state.activeSlot}_${Date.now()}.png`;
    a.href = rec.canvas.toDataURL('image/png');
    a.click();
  });

  $('#btnFullscreen').addEventListener('click', () => {
    const el = $('.stage-frame');
    if (!document.fullscreenElement) el.requestFullscreen?.();
    else document.exitFullscreen?.();
  });

  $$('.kbtn').forEach((btn) => {
    const vk = Number(btn.dataset.vk);
    btn.addEventListener('mousedown', (e) => { e.preventDefault(); sendKey(0, vk); });
    btn.addEventListener('mouseup', () => sendKey(1, vk));
    btn.addEventListener('touchstart', (e) => { e.preventDefault(); sendKey(0, vk); });
    btn.addEventListener('touchend', (e) => { e.preventDefault(); sendKey(1, vk); });
  });

  function sendKey(action, vk) {
    if ($('#cbBroadcastKeys').checked) {
      for (const [, rec] of state.wsMap.entries()) {
        if (rec.ws?.readyState === WebSocket.OPEN) rec.ws.send(JSON.stringify({ type: 'key', action, vk }));
      }
    } else {
      const rec = state.wsMap.get(`${state.selectedNodeId}:${state.activeSlot}`);
      if (rec?.ws?.readyState === WebSocket.OPEN) rec.ws.send(JSON.stringify({ type: 'key', action, vk }));
    }
  }

  function mapJsKeyToMerVk(e) {
    if (e.key === 'Enter') return 13;
    if (e.key === 'ArrowLeft') return 37;
    if (e.key === 'ArrowUp') return 38;
    if (e.key === 'ArrowRight') return 39;
    if (e.key === 'ArrowDown') return 40;
    if (e.key === 'F1') return 112;
    if (e.key === 'F2') return 113;
    if (e.key === ' ') return 32;
    if (e.key === 'Backspace') return 8;
    if (e.key.length === 1) {
      const c = e.key.toUpperCase().charCodeAt(0);
      if ((c >= 48 && c <= 57) || (c >= 65 && c <= 90)) return c;
    }
    return -1;
  }

  window.addEventListener('keydown', (e) => {
    if (state.view !== 'play' || ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName)) return;
    const vk = mapJsKeyToMerVk(e);
    if (vk > 0 && state.wsMap.has(`${state.selectedNodeId}:${state.activeSlot}`)) { e.preventDefault(); sendKey(0, vk); }
  });
  window.addEventListener('keyup', (e) => {
    if (state.view !== 'play' || ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName)) return;
    const vk = mapJsKeyToMerVk(e);
    if (vk > 0 && state.wsMap.has(`${state.selectedNodeId}:${state.activeSlot}`)) { e.preventDefault(); sendKey(1, vk); }
  });

  // ==================== Canvas Grid & WebSocket ====================
  function closeAllWs() {
    for (const [, rec] of state.wsMap.entries()) { try { rec.ws.close(); } catch {} }
    state.wsMap.clear();
  }

  function computeCardCanvasSize(nativeW, nativeH, tabId) {
    const key = `${state.selectedNodeId}:${tabId}`;
    if (state.customCardScale.has(key)) {
      const sc = state.customCardScale.get(key);
      return { w: Math.round(nativeW * sc), h: Math.round(nativeH * sc) };
    }
    if (state.zoom === 'fit') {
      const stage = $('.stage-frame');
      const availH = Math.max(320, (stage ? stage.clientHeight : 620) - 96);
      const availW = Math.max(240, (stage ? stage.clientWidth : 900) - 48);
      const count = Math.max(1, getNodeSlots(state.selectedNodeId).length);
      const perColW = count === 1 ? availW : Math.max(220, Math.floor((availW - (count - 1) * 18) / Math.min(count, 4)));
      const scale = Math.min(2.2, Math.max(0.75, Math.min(availH / nativeH, perColW / nativeW)));
      return { w: Math.round(nativeW * scale), h: Math.round(nativeH * scale) };
    }
    const z = Number(state.zoom) || 1;
    return { w: Math.round(nativeW * z), h: Math.round(nativeH * z) };
  }

  function applySlotDimensions() {
    $$('.emu-card').forEach((card) => {
      const tabId = Number(card.dataset.tab);
      const rec = state.wsMap.get(`${state.selectedNodeId}:${tabId}`);
      const nw = rec?.frameW || state.resW;
      const nh = rec?.frameH || state.resH;
      const dim = computeCardCanvasSize(nw, nh, tabId);
      card.style.width = dim.w + 'px';
      const body = card.querySelector('.emu-body');
      body.style.width = dim.w + 'px';
      body.style.height = dim.h + 'px';
      const canvas = card.querySelector('.emu-canvas');
      if (canvas) { canvas.style.width = dim.w + 'px'; canvas.style.height = dim.h + 'px'; }
    });
  }

  function bindCardResizeHandle(handle, card, tabId) {
    const key = `${state.selectedNodeId}:${tabId}`;
    handle.addEventListener('dblclick', (e) => {
      e.stopPropagation();
      state.customCardScale.delete(key);
      applySlotDimensions();
    });
    handle.addEventListener('mousedown', (e) => {
      e.preventDefault(); e.stopPropagation();
      const rec = state.wsMap.get(key);
      const nw = rec?.frameW || state.resW;
      const nh = rec?.frameH || state.resH;
      const startX = e.clientX;
      const startW = card.getBoundingClientRect().width;
      const onMove = (ev) => {
        const newW = Math.max(160, Math.min(1100, startW + (ev.clientX - startX)));
        const sc = newW / nw;
        state.customCardScale.set(key, sc);
        const w = Math.round(nw * sc), h = Math.round(nh * sc);
        card.style.width = w + 'px';
        const body = card.querySelector('.emu-body');
        body.style.width = w + 'px'; body.style.height = h + 'px';
        const canvas = card.querySelector('.emu-canvas');
        if (canvas) { canvas.style.width = w + 'px'; canvas.style.height = h + 'px'; }
      };
      const onUp = () => { window.removeEventListener('mousemove', onMove); window.removeEventListener('mouseup', onUp); };
      window.addEventListener('mousemove', onMove);
      window.addEventListener('mouseup', onUp);
    });
  }

  function connectTabWs(nodeId, tabId, canvas, fpsEl, dotEl) {
    const key = `${nodeId}:${tabId}`;
    const prev = state.wsMap.get(key);
    if (prev) { try { prev.ws.close(); } catch {} }
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const q = state.token ? ('?token=' + encodeURIComponent(state.token)) : '';
    const ws = new WebSocket(`${proto}//${location.host}/ws/view/${encodeURIComponent(nodeId)}/${tabId}${q}`);
    ws.binaryType = 'arraybuffer';
    const ctx = canvas.getContext('2d');
    const rec = { ws, canvas, ctx, frameW: state.resW, frameH: state.resH, drawing: false };
    state.wsMap.set(key, rec);

    ws.onmessage = async (ev) => {
      if (!(ev.data instanceof ArrayBuffer) || ev.data.byteLength <= 13) return;
      const dv = new DataView(ev.data);
      const w = dv.getInt32(0, false);
      const h = dv.getInt32(4, false);
      const fpsTenths = dv.getInt32(8, false);
      const sleeping = (dv.getUint8(12) & 1) !== 0;

      rec.frameW = w; rec.frameH = h;
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w; canvas.height = h;
        applySlotDimensions();
      }
      fpsEl.textContent = (fpsTenths / 10).toFixed(0) + ' FPS';
      dotEl.className = 'status-dot ' + (sleeping ? 'sleeping' : 'running');

      if (rec.drawing) return;
      rec.drawing = true;
      try {
        const blob = new Blob([ev.data.slice(13)], { type: 'image/jpeg' });
        if (typeof createImageBitmap === 'function') {
          const bmp = await createImageBitmap(blob);
          ctx.drawImage(bmp, 0, 0, w, h);
          bmp.close();
        } else {
          const url = URL.createObjectURL(blob);
          const img = new Image();
          img.onload = () => { ctx.drawImage(img, 0, 0, w, h); URL.revokeObjectURL(url); };
          img.src = url;
        }
      } catch {} finally { rec.drawing = false; }
    };
    ws.onclose = () => { if (state.wsMap.get(key) === rec) state.wsMap.delete(key); };
  }

  function bindCanvasPointer(canvas, nodeId, tabId) {
    let down = false;
    const key = `${nodeId}:${tabId}`;
    const coords = (cx, cy) => {
      const r = canvas.getBoundingClientRect();
      return {
        x: Math.max(0, Math.min(canvas.width - 1, Math.round(((cx - r.left) / Math.max(1, r.width)) * canvas.width))),
        y: Math.max(0, Math.min(canvas.height - 1, Math.round(((cy - r.top) / Math.max(1, r.height)) * canvas.height)))
      };
    };
    const sendMouse = (action, pt) => {
      const rec = state.wsMap.get(key);
      if (rec?.ws?.readyState === WebSocket.OPEN) rec.ws.send(JSON.stringify({ type: 'mouse', action, x: pt.x, y: pt.y }));
    };
    canvas.addEventListener('mousedown', (e) => { state.activeSlot = tabId; highlightActiveSlot(); down = true; sendMouse('DOWN', coords(e.clientX, e.clientY)); });
    window.addEventListener('mouseup', (e) => { if (!down) return; down = false; sendMouse('UP', coords(e.clientX, e.clientY)); });
    canvas.addEventListener('mousemove', (e) => { if (down) sendMouse('DRAG', coords(e.clientX, e.clientY)); });
    canvas.addEventListener('touchstart', (e) => { e.preventDefault(); state.activeSlot = tabId; highlightActiveSlot(); down = true; sendMouse('DOWN', coords(e.touches[0].clientX, e.touches[0].clientY)); });
    canvas.addEventListener('touchmove', (e) => { e.preventDefault(); if (down) sendMouse('DRAG', coords(e.touches[0].clientX, e.touches[0].clientY)); });
    canvas.addEventListener('touchend', (e) => { e.preventDefault(); down = false; sendMouse('UP', coords(e.changedTouches[0].clientX, e.changedTouches[0].clientY)); });
  }

  function highlightActiveSlot() {
    $$('.emu-card').forEach((c) => c.classList.toggle('active', Number(c.dataset.tab) === state.activeSlot));
    $('#keypadTargetLabel').textContent = 'Ô ' + state.activeSlot;
  }

  function renderSlots() {
    const grid = $('#tabGrid');
    if (!state.selectedNodeId) {
      grid.innerHTML = `
        <div class="onboarding-card">
          <h3>🚀 Hub đã sẵn sàng — Chưa có máy Agent kết nối</h3>
          <p class="muted">Chạy <code>qltk-agent.jar</code> trên Máy Công Ty (Ubuntu) và Máy Ở Nhà (Windows) để tự động hiện lên thanh bên trái:</p>
          <pre># Máy Công Ty (Ubuntu):\n./run_agent_ubuntu.sh --hub wss://${location.host}/ws/agent --node cong-ty --label "Máy Công Ty (Ubuntu)" --key &lt;AGENT_KEY&gt;\n\n# Máy Ở Nhà (Windows):\nrun_agent_windows.bat</pre>
        </div>`;
      return;
    }

    const slots = getNodeSlots(state.selectedNodeId);
    const runningByTab = new Map();
    for (const t of (state.overview?.tabs || [])) {
      runningByTab.set(t.tab, t);
      if (!slots.includes(t.tab)) slots.push(t.tab);
    }
    slots.sort((a, b) => a - b);

    closeAllWs();
    const jars = state.overview?.jars || [];
    grid.innerHTML = '';

    for (const tabId of slots) {
      const running = runningByTab.get(tabId);
      const card = document.createElement('div');
      card.className = 'emu-card' + (tabId === state.activeSlot ? ' active' : '');
      card.dataset.tab = String(tabId);
      card.addEventListener('click', () => { state.activeSlot = tabId; highlightActiveSlot(); });

      const titleText = running
        ? `Tab ${tabId} · ${running.account || running.jarName}`
        : `Tab ${tabId} (Ô ${tabId}) · Chờ nạp`;

      const head = document.createElement('div');
      head.className = 'emu-head';
      head.innerHTML = `
        <span class="status-dot ${running ? (running.sleeping ? 'sleeping' : 'running') : ''}"></span>
        <span class="emu-title" title="${titleText}">${titleText}</span>
        <span class="fps-pill">${running ? Math.round(running.fps || 0) : 0} FPS</span>
        <div class="head-actions">
          <button class="mini-btn ${running?.sleeping ? 'active' : ''}" data-act="sleep" title="Ngủ / Thức">🌿</button>
          <button class="mini-btn" data-act="restart" title="Khởi động lại">🔄</button>
          <button class="mini-btn" data-act="close" title="Đóng">✕</button>
        </div>
      `;
      const dotEl = head.querySelector('.status-dot');
      const fpsEl = head.querySelector('.fps-pill');
      head.querySelector('[data-act="sleep"]').addEventListener('click', async (e) => {
        e.stopPropagation();
        if (!running) return;
        const cmd = running.sleeping ? 'WAKE' : 'SLEEP';
        await api(nodeUrl('/tabs/action'), { method: 'POST', json: { tab: tabId, cmd } });
        toast((cmd === 'SLEEP' ? 'Đã Ngủ Tab ' : 'Đã Thức Tab ') + tabId);
        refreshSelectedNodeOverview(false);
      });
      head.querySelector('[data-act="restart"]').addEventListener('click', async (e) => {
        e.stopPropagation();
        if (!running) return;
        await api(nodeUrl('/tabs/restart'), { method: 'POST', json: { tab: tabId } });
        toast('Đang khởi động lại Tab ' + tabId);
        setTimeout(() => refreshSelectedNodeOverview(true), 700);
      });
      head.querySelector('[data-act="close"]').addEventListener('click', async (e) => {
        e.stopPropagation();
        if (running) {
          await api(nodeUrl('/tabs/stop'), { method: 'POST', json: { tab: tabId } });
          toast('Đã dừng Tab ' + tabId);
          await refreshSelectedNodeOverview(true);
        } else if (slots.length > 1) {
          state.slotsByNode.set(state.selectedNodeId, slots.filter((x) => x !== tabId));
          renderSlots();
        }
      });

      const nw = running ? running.width : state.resW;
      const nh = running ? running.height : state.resH;
      const dim = computeCardCanvasSize(nw, nh, tabId);
      card.style.width = dim.w + 'px';

      const body = document.createElement('div');
      body.className = 'emu-body';
      body.style.width = dim.w + 'px';
      body.style.height = dim.h + 'px';

      if (running) {
        const canvas = document.createElement('canvas');
        canvas.className = 'emu-canvas';
        canvas.width = nw; canvas.height = nh;
        canvas.style.width = dim.w + 'px'; canvas.style.height = dim.h + 'px';
        body.appendChild(canvas);
        bindCanvasPointer(canvas, state.selectedNodeId, tabId);
        connectTabWs(state.selectedNodeId, tabId, canvas, fpsEl, dotEl);
      } else {
        const jarOpts = jars.map((j) =>
          `<option value="${j.path.replace(/"/g, '&quot;')}" ${j.isDefault ? 'selected' : ''}>${j.name}</option>`
        ).join('');
        body.innerHTML = `
          <div class="emu-empty">
            <div class="empty-icon">📦</div>
            <div class="empty-title">Nạp .JAR cho Ô ${tabId}</div>
            ${jars.length > 0 ? `<select class="ctrl-select slot-jar-pick">${jarOpts}</select>` : ''}
            <button class="cta-btn cta-emerald" data-launch="default">🚀 Mở nhanh bản mặc định</button>
            <button class="cta-btn cta-gold" data-launch="picker">👤 Chọn tài khoản mở Tab</button>
            <button class="cta-btn cta-dark" data-launch="upload">📁 Nhập .JAR từ thiết bị</button>
          </div>
        `;
        body.querySelector('[data-launch="default"]').addEventListener('click', () => {
          const sel = body.querySelector('.slot-jar-pick');
          launchSlot(tabId, sel ? sel.value : '', null);
        });
        body.querySelector('[data-launch="picker"]').addEventListener('click', openAccountPickerModal);
        body.querySelector('[data-launch="upload"]').addEventListener('click', () => {
          state.uploadTargetSlot = tabId;
          $('#slotJarFileInput').click();
        });
      }

      const resizeHandle = document.createElement('div');
      resizeHandle.className = 'resize-handle';
      resizeHandle.title = 'Kéo để đổi kích thước (nhấp đúp để đặt lại)';
      bindCardResizeHandle(resizeHandle, card, tabId);
      body.appendChild(resizeHandle);

      card.appendChild(head);
      card.appendChild(body);
      grid.appendChild(card);
    }
  }

  async function launchSlot(tabId, jarPath, forceAutoLogin) {
    if (!state.selectedNodeId) return toast('Chưa chọn máy');
    try {
      const payload = { tab: tabId, jar: jarPath || '', width: state.resW, height: state.resH, eco: state.mode === 'eco' };
      if (forceAutoLogin !== null && forceAutoLogin !== undefined) { payload.autoLogin = forceAutoLogin; payload.multiData = true; }
      await api(nodeUrl('/tabs/launch'), { method: 'POST', json: payload });
      const slots = getNodeSlots(state.selectedNodeId);
      if (!slots.includes(tabId)) slots.push(tabId);
      state.activeSlot = tabId;
      toast(`Đang khởi động Tab ${tabId}...`);
      await refreshSelectedNodeOverview(true);
    } catch (err) { toast('Lỗi: ' + err.message); }
  }

  async function uploadJarFile(file) {
    const buf = await file.arrayBuffer();
    const headers = {};
    if (state.token) headers['X-QLTK-Token'] = state.token;
    const res = await fetch(nodeUrl('/jars/upload?name=' + encodeURIComponent(file.name)), { method: 'POST', headers, body: buf });
    const data = await res.json();
    if (!res.ok || !data.ok) throw new Error(data.error || 'Upload lỗi');
    return data;
  }

  $('#slotJarFileInput').addEventListener('change', async (e) => {
    const f = e.target.files?.[0]; e.target.value = '';
    if (!f) return;
    try {
      const up = await uploadJarFile(f);
      toast('Đã tải lên ' + up.name);
      await refreshSelectedNodeOverview(false);
      if (state.uploadTargetSlot) await launchSlot(state.uploadTargetSlot, up.path, null);
    } catch (err) { toast('Lỗi: ' + err.message); }
  });

  async function openAccountPickerModal() {
    if (!state.selectedNodeId) return;
    try {
      const data = await api(nodeUrl('/accounts'));
      const rows = (data.accounts || []).filter((a) => a.user && a.user.trim());
      $('#modalTitle').textContent = '👤 Chọn tài khoản mở riêng (đúng Tab N)';
      $('#modalBody').innerHTML = `
        <input id="pickerSearch" class="ctrl-input" style="width:100%;margin-bottom:10px;" placeholder="Tìm tài khoản hoặc server..." />
        <div id="pickerList" class="jar-list" style="max-height:55vh;"></div>`;
      const draw = () => {
        const q = foldVi($('#pickerSearch').value.trim());
        const filtered = rows.filter((a) => !q || foldVi(a.user).includes(q) || foldVi(a.server).includes(q) || ('tab ' + a.tab).includes(q));
        $('#pickerList').innerHTML = filtered.length === 0 ? '<p class="muted">Không có tài khoản khớp.</p>' : filtered.map((a) => `
          <div class="jar-row">
            <div><strong>${a.user}</strong> <span class="muted">${a.server ? '| ' + a.server : ''} (Tab ${a.tab})</span></div>
            <button class="tool-btn gold" data-pick-tab="${a.tab}">Mở Tab ${a.tab}</button>
          </div>`).join('');
        $$('#pickerList [data-pick-tab]').forEach((b) => b.addEventListener('click', async () => {
          closeModal(); await launchSlot(Number(b.dataset.pickTab), '', true);
        }));
      };
      $('#pickerSearch').addEventListener('input', draw);
      draw(); openModal();
    } catch (err) { toast(err.message); }
  }

  // ==================== Accounts / Proxies / JARs Views ====================
  async function loadAccountsView() {
    if (!state.selectedNodeId) return;
    $('#accNodeTitle').textContent = state.selectedNodeId;
    try {
      const data = await api(nodeUrl('/accounts'));
      state.accounts = data.accounts || []; state.servers = data.servers || [];
      renderAccountsTable();
    } catch (err) { toast(err.message); }
  }

  function renderAccountsTable() {
    const tb = $('#accountsTable tbody'); tb.innerHTML = '';
    state.accounts.forEach((a, idx) => {
      const tr = document.createElement('tr');
      tr.innerHTML = `
        <td><strong>Tab ${idx + 1}</strong></td>
        <td><input data-f="user" value="${(a.user || '').replace(/"/g, '&quot;')}" /></td>
        <td><input data-f="pass" type="password" value="${(a.pass || '').replace(/"/g, '&quot;')}" /></td>
        <td><input data-f="server" list="srvDatalist" value="${(a.server || '').replace(/"/g, '&quot;')}" /></td>
        <td>
          <button class="tool-btn emerald" data-open="${idx + 1}" style="padding:4px 8px;font-size:12px;">▶ Mở</button>
          <button class="tool-btn danger" data-del="${idx}" style="padding:4px 8px;font-size:12px;">✕</button>
        </td>`;
      tr.querySelectorAll('input').forEach((inp) => inp.addEventListener('input', () => { state.accounts[idx][inp.dataset.f] = inp.value; }));
      tr.querySelector('[data-open]').addEventListener('click', async () => {
        state.view = 'play';
        $$('.nav-item').forEach((b) => b.classList.toggle('active', b.dataset.view === 'play'));
        $$('.view').forEach((sec) => sec.classList.toggle('active', sec.id === 'view-play'));
        await launchSlot(idx + 1, '', true);
      });
      tr.querySelector('[data-del]').addEventListener('click', () => { state.accounts.splice(idx, 1); renderAccountsTable(); });
      tb.appendChild(tr);
    });
    let dl = $('#srvDatalist'); if (!dl) { dl = document.createElement('datalist'); dl.id = 'srvDatalist'; document.body.appendChild(dl); }
    dl.innerHTML = state.servers.map((s) => `<option value="${s}"></option>`).join('');
  }

  $('#btnAccAdd').addEventListener('click', () => { state.accounts.push({ tab: state.accounts.length + 1, user: '', pass: '', server: state.servers[0] || '' }); renderAccountsTable(); });
  $('#btnAccImport').addEventListener('click', () => {
    $('#modalTitle').textContent = '📋 Nhập nhanh (user|pass|server)';
    $('#modalBody').innerHTML = `<textarea id="quickAccArea" class="ctrl-input" style="width:100%;height:190px;font-family:monospace;"></textarea>
      <div style="margin-top:10px;text-align:right;"><button class="tool-btn gold" id="btnConfirmImport">Thêm</button></div>`;
    $('#btnConfirmImport').addEventListener('click', () => {
      for (const raw of $('#quickAccArea').value.split(/\r?\n/)) {
        const l = raw.trim(); if (!l) continue;
        const p = l.split(/[|:\t]/);
        state.accounts.push({ tab: state.accounts.length + 1, user: (p[0] || '').trim(), pass: (p[1] || '').trim(), server: (p[2] || state.servers[0] || '').trim() });
      }
      renderAccountsTable(); closeModal();
    });
    openModal();
  });
  $('#btnAccSave').addEventListener('click', async () => {
    try { await api(nodeUrl('/accounts'), { method: 'POST', json: { accounts: state.accounts, servers: state.servers } }); toast('Đã lưu accounts.txt'); }
    catch (err) { toast(err.message); }
  });

  async function loadProxiesView() {
    if (!state.selectedNodeId) return;
    $('#proxyNodeTitle').textContent = state.selectedNodeId;
    try {
      const data = await api(nodeUrl('/proxies'));
      state.proxies = data.proxies || []; state.tabProxyMap = data.tabProxyMap || {};
      renderProxiesView();
    } catch (err) { toast(err.message); }
  }

  function renderProxiesView() {
    const tb = $('#proxiesTable tbody'); tb.innerHTML = '';
    state.proxies.forEach((p, idx) => {
      const tr = document.createElement('tr');
      tr.innerHTML = `
        <td><input data-f="name" value="${p.name || ''}" /></td>
        <td><select data-f="type"><option value="socks5" ${p.type !== 'http' ? 'selected' : ''}>socks5</option><option value="http" ${p.type === 'http' ? 'selected' : ''}>http</option></select></td>
        <td><input data-f="host" value="${p.host || ''}" /></td>
        <td><input data-f="port" type="number" value="${p.port || 0}" /></td>
        <td><input data-f="user" value="${p.user || ''}" /></td>
        <td><input data-f="pass" type="password" value="${p.pass || ''}" /></td>
        <td>
          <button class="tool-btn" data-test="${idx}" style="padding:4px 7px;font-size:12px;">Test</button>
          <button class="tool-btn danger" data-del="${idx}" style="padding:4px 7px;font-size:12px;">✕</button>
        </td>`;
      tr.querySelectorAll('input,select').forEach((el) => el.addEventListener('input', () => {
        state.proxies[idx][el.dataset.f] = el.dataset.f === 'port' ? Number(el.value) : el.value;
        if (el.dataset.f === 'name') refreshProxySelect();
      }));
      tr.querySelector('[data-test]').addEventListener('click', async () => {
        const it = state.proxies[idx];
        try {
          const r = await api(nodeUrl('/proxies/test'), { method: 'POST', json: { host: it.host, port: it.port } });
          toast(`Proxy ${it.name} OK (${r.latencyMs} ms)`);
        } catch (err) { toast(`Proxy lỗi: ${err.message}`); }
      });
      tr.querySelector('[data-del]').addEventListener('click', () => { state.proxies.splice(idx, 1); renderProxiesView(); });
      tb.appendChild(tr);
    });
    refreshProxySelect(); renderProxyMapChips();
  }
  function refreshProxySelect() { $('#proxyAssignSelect').innerHTML = state.proxies.filter((p) => p.name).map((p) => `<option value="${p.name}">${p.name} (${p.type})</option>`).join(''); }
  function renderProxyMapChips() {
    const entries = Object.entries(state.tabProxyMap).sort((a, b) => Number(a[0]) - Number(b[0]));
    $('#proxyMapList').innerHTML = entries.length === 0 ? '<span class="muted">Chưa gán proxy nào.</span>' : entries.map(([t, n]) =>
      `<span class="chip"><span>Tab ${t} → <strong>${n}</strong></span><button data-unmap="${t}">✕</button></span>`).join('');
    $$('#proxyMapList [data-unmap]').forEach((b) => b.addEventListener('click', () => { delete state.tabProxyMap[b.dataset.unmap]; renderProxyMapChips(); }));
  }
  $('#btnProxyAdd').addEventListener('click', () => { state.proxies.push({ name: 'proxy' + (state.proxies.length + 1), type: 'socks5', host: '', port: 1080, user: '', pass: '' }); renderProxiesView(); });
  $('#btnProxyAssign').addEventListener('click', () => {
    const pn = $('#proxyAssignSelect').value; if (!pn) return;
    for (const p of $('#proxyTabInput').value.trim().split(/[,;\s]+/).filter(Boolean)) {
      if (p.includes('-')) { const [a, b] = p.split('-').map(Number); if (a > 0 && b >= a) for (let k = a; k <= Math.min(200, b); k++) state.tabProxyMap[String(k)] = pn; }
      else if (Number(p) > 0) state.tabProxyMap[String(Number(p))] = pn;
    }
    renderProxyMapChips();
  });
  $('#btnProxySave').addEventListener('click', async () => {
    try { await api(nodeUrl('/proxies'), { method: 'POST', json: { proxies: state.proxies, tabProxyMap: state.tabProxyMap } }); toast('Đã lưu proxies.txt'); }
    catch (err) { toast(err.message); }
  });

  async function loadJarsAndSettings() {
    if (!state.selectedNodeId) return;
    $('#jarNodeTitle').textContent = state.selectedNodeId;
    await refreshSelectedNodeOverview(false);
    const s = state.overview?.settings || {};
    $('#setEmuPath').value = s.emulatorPath || ''; $('#setGamePath').value = s.gamePath || '';
    $('#setWidth').value = s.tabWidth || 240; $('#setHeight').value = s.tabHeight || 320;
    $('#setMaxTab').value = s.maxTab || 3; $('#setNstDelay').value = s.autoNstDelay ?? 10;
    $('#setNstTabs').value = s.autoNstTabs || '';
    $('#setMultiData').checked = !!s.multiData; $('#setAutoLogin').checked = !!s.autoLogin; $('#setAutoNst').checked = !!s.autoNst;

    const jars = state.overview?.jars || [];
    $('#jarLibraryList').innerHTML = jars.length === 0 ? '<p class="muted">Chưa có file .JAR.</p>' : jars.map((j) => `
      <div class="jar-row">
        <div><strong>${j.name}</strong><div class="muted">${(j.size / 1024 / 1024).toFixed(2)} MB ${j.isDefault ? '• ⭐ Mặc định' : ''}</div></div>
        <button class="tool-btn ${j.isDefault ? 'gold-outline' : ''}" data-set-default="${j.path.replace(/"/g, '&quot;')}">${j.isDefault ? 'Đang dùng' : 'Đặt mặc định'}</button>
      </div>`).join('');
    $$('#jarLibraryList [data-set-default]').forEach((b) => b.addEventListener('click', async () => {
      await api(nodeUrl('/settings'), { method: 'POST', json: { gamePath: b.dataset.setDefault } });
      toast('Đã đặt bản game mặc định'); loadJarsAndSettings();
    }));
  }
  $('#btnUploadJarGlobal').addEventListener('click', () => $('#jarUploadInput').click());
  $('#jarUploadInput').addEventListener('change', async (e) => {
    const f = e.target.files?.[0]; e.target.value = ''; if (!f) return;
    try { const up = await uploadJarFile(f); toast('Đã tải lên ' + up.name); loadJarsAndSettings(); } catch (err) { toast(err.message); }
  });
  $('#btnSaveSettings').addEventListener('click', async () => {
    try {
      await api(nodeUrl('/settings'), {
        method: 'POST', json: {
          emulatorPath: $('#setEmuPath').value.trim(), gamePath: $('#setGamePath').value.trim(),
          tabWidth: Number($('#setWidth').value) || 240, tabHeight: Number($('#setHeight').value) || 320,
          maxTab: Number($('#setMaxTab').value) || 3, autoNstDelay: Number($('#setNstDelay').value) || 10,
          autoNstTabs: $('#setNstTabs').value.trim(),
          multiData: $('#setMultiData').checked, autoLogin: $('#setAutoLogin').checked, autoNst: $('#setAutoNst').checked
        }
      });
      toast('Đã lưu settings.xml');
    } catch (err) { toast(err.message); }
  });

  // ==================== Unified Multi-Node Stats & Items ====================
  async function loadUnifiedStats(renderItemsToo) {
    try {
      state.statsData = await api('/api/aggregate/stats');
      renderStatsTable();
      if (renderItemsToo || state.view === 'items') renderItemsTable();
    } catch (err) { toast(err.message); }
  }

  function computeOP(r, srcMode, lockMode) {
    const has = [r.bagOL, r.bagOF, r.bagPL, r.bagPF, r.chestOL, r.chestOF, r.chestPL, r.chestPF].some((x) => x !== null && x !== undefined);
    if (!has) return null;
    let o = 0, p = 0;
    if (srcMode === 0 || srcMode === 1) {
      if (lockMode === 0 || lockMode === 2) { o += r.bagOL || 0; p += r.bagPL || 0; }
      if (lockMode === 0 || lockMode === 1) { o += r.bagOF || 0; p += r.bagPF || 0; }
    }
    if (srcMode === 0 || srcMode === 2) {
      if (lockMode === 0 || lockMode === 2) { o += r.chestOL || 0; p += r.chestPL || 0; }
      if (lockMode === 0 || lockMode === 1) { o += r.chestOF || 0; p += r.chestPF || 0; }
    }
    return [o, p];
  }

  function renderStatsTable() {
    if (!state.statsData) return;
    const nodeFilter = $('#statsNodeFilter').value;
    const srcMode = Number($('#statsSource').value);
    const lockMode = Number($('#statsLock').value);
    const rows = (state.statsData.rows || []).filter((r) => nodeFilter === 'all' || r.nodeId === nodeFilter);
    let totalGold = 0, totalGems = 0, totalGG = 0, totalO = 0, totalP = 0;

    const tb = $('#statsTable tbody'); tb.innerHTML = '';
    for (const r of rows) {
      if (r.gold) totalGold += Number(r.gold);
      if (r.gems) totalGems += Number(r.gems);
      if (r.giftGems) totalGG += Number(r.giftGems);
      const op = computeOP(r, srcMode, lockMode);
      if (op) { totalO += op[0]; totalP += op[1]; }
      const seen = r.online ? '<span class="badge-online">● Đang chạy</span>' : `<span class="badge-offline">${r.lastSeenMs ? new Date(r.lastSeenMs).toLocaleTimeString('vi-VN') : 'Offline'}</span>`;
      const tr = document.createElement('tr');
      tr.innerHTML = `
        <td><span class="node-tag">${r.nodeLabel || r.nodeId}</span></td>
        <td><strong>${r.tab}</strong></td><td>${r.account}</td>
        <td>${r.character}${r.charClass ? ` <span class="muted">(${r.charClass})</span>` : ''}</td>
        <td>${fmtNum(r.level)}</td><td>${fmtNum(r.gold)}</td><td>${fmtNum(r.gems)}</td><td>${fmtNum(r.giftGems)}</td>
        <td>${r.pb ?? '—'}</td><td>${r.k2 ?? '—'}</td>
        <td><span class="clickable-orange" data-n="${r.nodeId}" data-t="${r.tab}" data-c="1">${op ? op[0] : '—'}</span></td>
        <td><span class="clickable-purple" data-n="${r.nodeId}" data-t="${r.tab}" data-c="2">${op ? op[1] : '—'}</span></td>
        <td>${seen}</td>`;
      tr.querySelectorAll('[data-t]').forEach((el) => el.addEventListener('click', () => showTabItemsModal(el.dataset.n, Number(el.dataset.t), Number(el.dataset.c))));
      tb.appendChild(tr);
    }
    $('#statsSummaryBar').textContent = `Tổng NV: ${rows.length} • Vàng: ${fmtNum(totalGold)} • Ngọc: ${fmtNum(totalGems)} • Tặng ngọc: ${fmtNum(totalGG)} • Cam: ${totalO} • Tím: ${totalP}`;
  }

  function showTabItemsModal(nodeId, tab, colorMode) {
    const items = (state.statsData?.items || []).filter((it) => it.nodeId === nodeId && it.tab === tab && (colorMode === 1 ? it.isOrange : !it.isOrange));
    $('#modalTitle').textContent = `Chi tiết đồ ${colorMode === 1 ? 'Cam' : 'Tím'} — ${nodeId} / Tab ${tab} (${items.length} món)`;
    $('#modalBody').innerHTML = items.length === 0 ? '<p class="muted">Chưa có dữ liệu.</p>' : `<table class="data-table">
      <thead><tr><th>Nhân vật</th><th>Vị trí</th><th>Phái</th><th>Kiểu</th><th>Khóa</th><th>Lv</th><th>Tên đồ</th><th>Chỉ số</th><th>Độ hiếm</th></tr></thead>
      <tbody>${items.map((d) => `<tr><td>${d.character}</td><td>${d.source}</td><td>${d.classText}</td><td>${d.roleText}</td><td>${d.lockText}</td><td>${d.level}</td><td>${d.name}</td><td>${d.statsText}</td><td><strong>${d.rarityText}</strong></td></tr>`).join('')}</tbody></table>`;
    openModal();
  }

  function renderItemsTable() {
    if (!state.statsData) return;
    const nodeF = $('#fItemNode').value, typeF = $('#fItemType').value;
    const roleF = Number($('#fItemRole').value), clsF = Number($('#fItemClass').value);
    const colF = Number($('#fItemColor').value), lckF = Number($('#fItemLock').value), srcF = Number($('#fItemSource').value);
    const q = foldVi($('#fItemQuery').value.trim());

    const items = (state.statsData.items || []).filter((d) => {
      if (nodeF !== 'all' && d.nodeId !== nodeF) return false;
      if (srcF === 1 && !d.isBag) return false;
      if (srcF === 2 && d.isBag) return false;
      if (lckF === 1 && d.isLocked) return false;
      if (lckF === 2 && !d.isLocked) return false;
      if (colF === 1 && !d.isOrange) return false;
      if (colF === 2 && d.isOrange) return false;
      if (roleF > 0 && d.roleCode !== roleF) return false;
      if (clsF >= 1 && clsF <= 4 && d.clazz !== (clsF - 1)) return false;
      if (clsF === 5 && d.clazz >= 0 && d.clazz <= 3) return false;
      if (typeF !== '0') {
        const f = foldVi(d.name);
        if (typeF === 'vukhi') { if (!(d.slot >= 8 && d.slot <= 11) && !/^(kiem|dao|sung|gay|cung|chuy|song|phi tieu) /.test(f)) return false; }
        else if (typeF === 'mu') { if (!f.startsWith('mu ') && !f.includes(' mu ') && !f.startsWith('non ') && !f.includes(' non ')) return false; }
        else if (typeF === 'day') { if (!f.startsWith('day ') && !f.includes('day chuyen')) return false; }
        else if (!f.startsWith(typeF + ' ') && !f.includes(' ' + typeF + ' ')) return false;
      }
      if (q && !foldVi(d.name).includes(q) && String(d.level) !== q && !foldVi(d.character).includes(q)) return false;
      return true;
    });
    $('#itemsSummary').textContent = `Tổng khớp lọc trên tất cả máy: ${items.length} món`;
    $('#itemsTable tbody').innerHTML = items.map((d) => `
      <tr>
        <td><span class="node-tag">${d.nodeLabel || d.nodeId}</span></td>
        <td>${d.tab}</td><td>${d.account}</td><td>${d.character}</td><td>${d.source}</td>
        <td>${d.classText}</td><td>${d.roleText}</td>
        <td style="color:${d.isOrange ? 'var(--orange)' : 'var(--purple)'};font-weight:700;">${d.color}</td>
        <td>${d.lockText}</td><td>${d.level}</td><td>${d.name}</td><td>${d.statsText}</td><td><strong>${d.rarityText}</strong></td>
      </tr>`).join('');
  }

  $('#btnRefreshStats').addEventListener('click', () => loadUnifiedStats(false));
  $('#btnRefreshItems').addEventListener('click', () => loadUnifiedStats(true));
  ['#statsNodeFilter', '#statsSource', '#statsLock'].forEach((id) => $(id).addEventListener('change', renderStatsTable));
  ['#fItemNode', '#fItemType', '#fItemRole', '#fItemClass', '#fItemColor', '#fItemLock', '#fItemSource'].forEach((id) => $(id).addEventListener('change', renderItemsTable));
  $('#fItemQuery').addEventListener('input', renderItemsTable);

  function openModal() { $('#modalBackdrop').classList.remove('hidden'); }
  function closeModal() { $('#modalBackdrop').classList.add('hidden'); }
  $('#btnModalClose').addEventListener('click', closeModal);
  $('#modalBackdrop').addEventListener('click', (e) => { if (e.target === $('#modalBackdrop')) closeModal(); });

  async function refreshSelectedNodeOverview(forceRender) {
    if (!state.selectedNodeId) { renderSlots(); return; }
    try {
      const prevSig = (state.overview?.tabs || []).map((t) => `${t.tab}:${t.running}:${t.sleeping}`).join(',');
      state.overview = await api(nodeUrl('/overview'));
      const nextSig = (state.overview?.tabs || []).map((t) => `${t.tab}:${t.running}:${t.sleeping}`).join(',');
      if (forceRender || prevSig !== nextSig) renderSlots();
    } catch {
      if (forceRender) renderSlots();
    }
  }

  async function bootApp() {
    await refreshNodes();
    await refreshSelectedNodeOverview(true);
    clearInterval(bootApp._t);
    bootApp._t = setInterval(async () => {
      await refreshNodes();
      if (state.view === 'play' && state.selectedNodeId) await refreshSelectedNodeOverview(false);
    }, 3500);
  }

  async function init() {
    try {
      const headers = state.token ? { 'X-QLTK-Token': state.token } : {};
      const st = await (await fetch('/api/auth/status', { headers })).json();
      state.requiresAuth = !!st.requiresAuth;
      if (state.requiresAuth) $('#btnLogout').classList.remove('hidden');
      if (state.requiresAuth && !st.authenticated) {
        showLogin();
      } else {
        bootApp();
      }
    } catch {
      bootApp();
    }
  }

  window.addEventListener('resize', applySlotDimensions);
  init();
})();
