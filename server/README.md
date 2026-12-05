# 用药管家共享服务器

该服务供 0.6.0 及以上的「联网共享」使用。发布手机负责加密，服务器只保存可供已配对设备下载的最新备份密文。设备凭证独立于共享密钥。

## 使用 Docker Compose

准备一个指向服务器的域名，开放 TCP 80 和 443 端口。此方案由 Caddy 自动申请 HTTPS 证书。

```bash
cd server
printf 'MEDICINE_DOMAIN=care.example.com\n' > .env
umask 077
python3 -c 'import secrets; print(secrets.token_urlsafe(32))' > publish-code
docker compose up -d --build
curl --fail https://care.example.com/health
```

把示例域名换成自己的域名。返回 `medicine-care-relay` 和版本 `1` 后，打开发布手机的「联网共享」，填写相同的 HTTPS 地址和 `publish-code` 文件中的授权码。该授权码用于创建发布档案，请交给需要发布的人。接收设备通过 App 的一次性邀请二维码配对。

SQLite 数据库和备份密文位于 Compose 的 `relay-data` 卷，HTTPS 证书位于 `tls-data` 卷。升级容器前保留数据卷。首次部署已有其他服务占用 80、443 时，可以沿用下面的反向代理方式。

## 使用现有 HTTPS 反向代理

服务可用 Python 3.10 及以上运行，依赖标准库。在服务器上创建只供服务运行用户读取的发布授权码文件，然后启动：

```bash
python3 relay.py --bind 127.0.0.1 --port 8080 \
  --data /var/lib/medicine-care --publish-code-file /etc/medicine-care/publish-code
```

用你现有的服务管理器运行该命令，并把对应 HTTPS 域名代理到 `127.0.0.1:8080`。代理的请求体上限应允许 **260 MiB**，并透传 Content-Length、Authorization 和 X-Care 请求头。如果代理会缓冲大文件，应给缓冲目录留出相应空间。直接运行的 HTTP 监听地址留在本机。

## 发布与更新

- 服务器在文件完整接收并校验大小和摘要之后才切换当前版本。旧版和旧密钥代次的上传会被拒绝。
- 单设备撤销会终止该凭证的后续下载。更换共享密钥时，该档案的所有旧邀请与旧接收凭证会失效。用新密钥重新上传后，再让家人扫码。
- 0.6.1 提供「结束发布」。服务器会撤销该档案的邀请、接收凭证和上传权限，并删除最后一份密文。手机仅解除本机发布时，可以稍后重新连接或明确结束旧发布。接收方已下载的副本仍保存在接收手机。
- 发布手机使用本机凭证管理其共享。更换发布手机时，可在新手机重新配置发布并邀请家人配对。
- 开启「自动备份后上传」时，每次本机自动备份成功都会安排一次联网任务。任务在网络可用后上传当时最新的加密快照。发布端可通过「立即上传」主动更新。

仓库内的 API 测试可通过 `python3 -m unittest discover -s server -v` 运行。Android CI 使用独立的临时 HTTPS 服务测试配对、上传、刷新、撤销和密钥轮换。

已用 Docker Compose 部署 0.6.0 的服务器可以更新代码后运行 `docker compose up -d --build relay`，继续使用原数据卷。反向代理部署使用原启动参数重启新版 `relay.py`。旧版 App 仍可访问已发布的档案。
