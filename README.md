# 247 Cung Bay — Backend

Spring Boot standalone, tách ra từ `originaltaste-server` (Phase 2).

## Cấu trúc

```
vn.cungbay247/
├── CungBay247Application.java
├── common/
│   ├── response/ApiResponse.java    (copy từ originaltaste)
│   └── enumtype/StatusCode.java     (copy từ originaltaste)
├── tools/                            (từ com.nhatnam.server.tools.*, trừ vmb)
│   ├── config/, controller/, dto/, entity/, repository/, service/
│   └── ToolsException.java
└── vmb/                              (từ com.nhatnam.server.tools.vmb.*, sibling với tools)
    ├── config/, controller/, dto/, entity/, enumtype/, repository/, service/
    └── mail/ (sub-module mail)
```

**API endpoint GIỮ NGUYÊN**:
- `/api/tools/*` (auth, files, media, printers, todo, users)
- `/api/tools/vmb/*` (companies, expenses, finance, links, mail, todo)

## Build

```bash
cd 247cungbay
mvn clean package -DskipTests
```

JAR output: `target/cungbay247-server-0.0.1.jar`

## Run

```bash
export DB_USER=root
export DB_PASSWORD=yourpassword
export MAIL_USER=...
export MAIL_PASS=...

java --add-opens jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED \
  -jar target/cungbay247-server-0.0.1.jar
```

Default port **8081** (xem `application.yml`).

## Deploy cùng server với originaltaste

```
originaltaste → port 8080
247cungbay    → port 8081
```

Nginx reverse proxy mapping `/api/tools/*` → 8081, phần còn lại → 8080.

## Database

Dùng DB riêng `cungbay247`. Xem `split_database.sql` để migrate từ `nhatnam` cũ.

## Systemd service

```ini
# /etc/systemd/system/cungbay247.service
[Unit]
Description=247 Cung Bay Backend
After=network.target mysql.service

[Service]
Type=simple
User=app
WorkingDirectory=/opt/cungbay247
Environment="DB_USER=root"
Environment="DB_PASSWORD=yourpassword"
ExecStart=/usr/bin/java \
  --add-opens jdk.crypto.cryptoki/sun.security.pkcs11=ALL-UNNAMED \
  -jar /opt/cungbay247/cungbay247-server-0.0.1.jar
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable cungbay247
sudo systemctl start cungbay247
sudo journalctl -u cungbay247 -f
```
