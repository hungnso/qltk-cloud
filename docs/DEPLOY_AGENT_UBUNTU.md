# Cài đặt Agent trên Máy Công Ty (Ubuntu)

Agent chủ động mở kết nối **ra ngoài (`wss://` cổng 443)** về Hub nên xuyên qua mọi NAT/firewall công ty mà không cần mở port.

## Các bước cài đặt
1. Tạo thư mục `/opt/qltk-agent` (hoặc thư mục tùy chọn) và copy vào đó:
   - Toàn bộ file trong `dist/agent/` (`qltk-agent.jar`, `setup_agent_ubuntu.sh`, `run_agent_ubuntu.sh`, `qltk-agent.service`)
   - `MICRO_NST.jar` và file game `.jar` (ví dụ `HSO_AutoMain_v365_QLTK.jar`)
   - (Tùy chọn) `accounts.txt`, `proxies.txt`, `servers.txt`, `data/` nếu muốn giữ dữ liệu cũ
2. Cài Java 8 + `xvfb` (để render game mượt ngay cả khi tắt màn hình / không có GUI):
   ```bash
   chmod +x setup_agent_ubuntu.sh run_agent_ubuntu.sh
   ./setup_agent_ubuntu.sh
   ```
3. Mở `run_agent_ubuntu.sh` và điền đúng thông tin Hub của bạn:
   ```bash
   HUB_URL="wss://qltk.yourdomain.com/ws/agent"
   AGENT_KEY="KhoaBiMatAgent999"
   NODE_ID="cong-ty"
   NODE_LABEL="Máy Công Ty (Ubuntu)"
   ```
4. Chạy thử:
   ```bash
   ./run_agent_ubuntu.sh
   ```
   Khi thấy dòng `[Agent:cong-ty] Da ket noi Hub` là máy công ty đã hiện ngay trên trang web `https://qltk.yourdomain.com`!
5. *(Khuyên dùng)* Cho tự chạy ngầm kể cả khi khởi động lại máy:
   ```bash
   sudo nano qltk-agent.service   # sửa QLTK_HUB_URL, QLTK_AGENT_KEY, WorkingDirectory
   sudo cp qltk-agent.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemctl enable --now qltk-agent
   ```
