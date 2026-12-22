# Cài đặt Agent trên Máy Ở Nhà (Windows)

1. Copy `qltk-agent.jar` và `run_agent_windows.bat` (trong `dist/agent/`) vào thư mục `TOOL_QLTK` trên máy Windows ở nhà (cùng chỗ với `MICRO_NST.jar`, `accounts.txt`, `proxies.txt`, `data/`, `jre/`).
2. Chuột phải vào `run_agent_windows.bat` → **Edit**, sửa 4 dòng cấu hình cho khớp với Hub:
   ```bat
   set "QLTK_HUB_URL=wss://qltk.yourdomain.com/ws/agent"
   set "QLTK_AGENT_KEY=KhoaBiMatAgent999"
   set "QLTK_NODE_ID=o-nha"
   set "QLTK_NODE_LABEL=May O Nha (Windows)"
   ```
   *(Mẹo: nếu bạn muốn khi ngồi ở nhà vẫn nhìn thấy trực tiếp cửa sổ game trên màn hình Windows, thêm `--show-windows` vào cuối dòng chạy `java` trong file `.bat`.)*
3. Nhấp đúp `run_agent_windows.bat` để kết nối về Hub.
4. **Lưu ý Power Options trên Windows**: vào *Control Panel → Power Options*, đặt **Put the computer to sleep = Never** (chỉ cho phép tắt màn hình) để máy ở nhà treo 24/7 không bị ngắt mạng khi bạn đi làm.
