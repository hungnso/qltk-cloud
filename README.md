# QLTK CLOUD — Điều Khiển Treo Game J2ME Đa Máy Qua Web

Project độc lập theo kiến trúc **Hub + Multi-Machine Agent** (Java 8 thuần, không cần Node/npm/thư viện ngoài), cho phép điều khiển đồng thời **Máy Công Ty (Ubuntu)**, **Máy Ở Nhà (Windows)** và mọi VPS khác từ **1 domain duy nhất**.

## Cấu trúc thư mục
```text
qltk-cloud/
├── README.md
├── docs/
│   ├── DEPLOY_HUB_DOMAIN.md      # Triển khai Hub + trỏ domain (Cloudflare Tunnel 0đ hoặc VPS + Nginx)
│   ├── DEPLOY_AGENT_UBUNTU.md    # Cài Agent trên máy công ty (Ubuntu + xvfb + systemd)
│   └── DEPLOY_AGENT_WINDOWS.md   # Cài Agent trên máy ở nhà (Windows)
├── src/
│   ├── common/                   # Json, WsCodec (RFC 6455), Protocol dùng chung
│   ├── hub/                      # HubServer, NodeRegistry, HubMain (<30MB RAM)
│   ├── agent/                    # QltkConfig, TabManager, TabBootstrap, RmsStatsReader, OrangeRarity, AgentClient
│   └── web/                      # Giao diện Web Dark-mode (index.html, app.css, app.js)
├── scripts/
│   ├── build.ps1                 # Biên dịch ra dist/hub/qltk-hub.jar & dist/agent/qltk-agent.jar + chạy test
│   ├── hub/                      # Script chạy & systemd cho Hub
│   └── agent/                    # Script chạy & systemd cho Agent (Ubuntu & Windows)
└── tests/
    └── QltkCloudTests.java       # Kiểm thử tự động Hub <-> 2 Agent (RPC, Auth, Upload, Stats gộp, Canvas WS)
```

## Build & Kiểm thử
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1
```
Kết quả sau build:
- `dist/hub/qltk-hub.jar` (~65 KB): chạy Web Hub trung tâm (nhúng sẵn giao diện Web).
- `dist/agent/qltk-agent.jar` (~125 KB): chạy trên máy Ubuntu công ty và máy Windows ở nhà.

## Tài liệu triển khai
1. Dựng Hub lên domain: xem [docs/DEPLOY_HUB_DOMAIN.md](docs/DEPLOY_HUB_DOMAIN.md)
2. Kết nối Máy Công Ty (Ubuntu): xem [docs/DEPLOY_AGENT_UBUNTU.md](docs/DEPLOY_AGENT_UBUNTU.md)
3. Kết nối Máy Ở Nhà (Windows): xem [docs/DEPLOY_AGENT_WINDOWS.md](docs/DEPLOY_AGENT_WINDOWS.md)
