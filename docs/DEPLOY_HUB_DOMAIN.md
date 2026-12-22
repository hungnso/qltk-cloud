# Triển khai QLTK Cloud Hub lên Domain

Hub chỉ làm cầu nối Web + WebSocket + gộp dữ liệu (không chạy game) nên tốn **< 30 MB RAM**. Bạn có 2 cách đưa lên domain `https://qltk.yourdomain.com`:

---

## Cách 1: Dùng **Cloudflare Tunnel** (Miễn phí 0đ/tháng, không cần mở port)
Phù hợp khi đặt Hub trên VPS nhỏ hoặc đặt ngay trên máy Ubuntu ở công ty / máy ở nhà.

1. Trỏ DNS domain của bạn sang **Cloudflare (Free)**.
2. Copy thư mục `dist/hub/` lên máy chạy Hub (ví dụ `/opt/qltk-hub/`):
   ```bash
   chmod +x setup_hub_ubuntu.sh run_hub.sh
   ./setup_hub_ubuntu.sh
   ```
3. Chạy Hub với mật khẩu web & khóa Agent riêng:
   ```bash
   QLTK_HUB_PASS="MatKhauWebManh123" QLTK_AGENT_KEY="KhoaBiMatAgent999" ./run_hub.sh
   ```
   *(Hoặc cài chạy ngầm tự khởi động bằng file `qltk-hub.service`: sửa mật khẩu rồi copy vào `/etc/systemd/system/qltk-hub.service`, chạy `sudo systemctl enable --now qltk-hub`.)*
4. Cài `cloudflared` (Cloudflare Zero Trust → **Networks → Tunnels → Create a tunnel**), chạy lệnh install token Cloudflare cung cấp, rồi tạo **Public Hostname**:
   - **Subdomain**: `qltk` | **Domain**: `yourdomain.com`
   - **Service**: `HTTP` → `http://127.0.0.1:8080`
5. Xong! Truy cập `https://qltk.yourdomain.com` (Cloudflare tự cấp SSL HTTPS và hỗ trợ WebSocket `wss://qltk.yourdomain.com/ws/agent` mặc định).

---

## Cách 2: VPS Ubuntu có IP tĩnh + **Nginx + Let's Encrypt SSL**
1. Cài Hub vào `/opt/qltk-hub/` và bật `qltk-hub.service` (lắng nghe `127.0.0.1:8080`).
2. Trỏ bản ghi DNS `A`: `qltk.yourdomain.com` → `<IP_VPS>`.
3. Cấu hình Nginx hỗ trợ WebSocket & upload `.JAR`:
   ```nginx
   server {
       server_name qltk.yourdomain.com;
       client_max_body_size 32M;

       location / {
           proxy_pass http://127.0.0.1:8080;
           proxy_http_version 1.1;
           proxy_set_header Upgrade $http_upgrade;
           proxy_set_header Connection "upgrade";
           proxy_set_header Host $host;
           proxy_read_timeout 3600s;
           proxy_send_timeout 3600s;
       }
   }
   ```
4. Cài SSL miễn phí:
   ```bash
   sudo certbot --nginx -d qltk.yourdomain.com
   ```
