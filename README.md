# PotatoMapArtGuard

PotatoMapArtGuard 是面向 **Folia 26.3 + Java 25** 的地图画保护插件。玩家可以在指定世界内提交建成的地图画，管理员可在游戏内或 WebUI 审核。作品通过后，作者和受信玩家可以拍图、署名和复制。其他网站可以接入审核通过的作品。

当前版本为 **1.0.14**，源码采用 [MIT 许可证](LICENSE)。插件本体可以独立运行。可选软依赖为 **CraftEngine**（地图画中心贴图）和 **TrMenu**（连接服务器已有的菜单）。

## 安装插件

1. 从 [GitHub Releases](https://github.com/Chinyou-c/potatomapartguard/releases/latest) 下载插件 JAR，放入服务端的 `plugins/`，启动服务端生成配置。
2. 编辑 `plugins/PotatoMapArtGuard/config.yml`。将 `map-art-world` 设为一个已加载的世界名或完整维度键，例如 `art` 或 `example:art`，再执行 `/pmag reload`。配置项见 [默认配置](src/main/resources/config.yml)。
3. 在游戏里进入对应世界，用 `/pmag border` 查看地图边界。完成作品后站在一角执行 `/pmag pos1`，在 **5 分钟**内到对角执行 `/pmag pos2` 提交。选区在水平面上按区块边界对齐，提交成功后得到申请编号。
4. 管理员可用 `/pmag list` 查看待审申请，用 `/pmag approve <申请ID>` 或 `/pmag reject <申请ID> [原因]` 处理。需要看图审核时，部署下文的 WebUI。

## 功能

- **单世界限制**。每个服务端实例通过 `map-art-world` 指定一个地图画世界。选区提交、区域保护、空地图拍图门禁、地图署名和官方复制都在这个世界生效。玩家仍可在其他世界打开地图画中心、查看申请或管理信任。
- **选区保护与协作**。待审、已通过和已拒绝的选区都会受到保护。作者和受信玩家可按权限修改自己的区域，插件拦截其他玩家放置或破坏方块，也会保护选区免受爆炸破坏。火焰、桶和液体、活塞以及实体或物品展示框的保护可配置。管理员可设选区边长和每人申请数量上限，`apply.max-per-player: 0` 表示不限数量。
- **空地图右键门禁**。在地图画世界手持空地图右键时，插件检查地图实际覆盖的 **128 × 128** 范围。范围内出现未提交、待审核、已拒绝、正在销毁或当前玩家无权使用的区域时，插件拦截拍图。整个范围由已通过作品覆盖时，默认允许对应作者和受信玩家拍图。管理员可用 `map-write-guard.allow-create-in-approved` 关闭手动拍图，并用 `apply.auto-generate-maps` 开启审核通过后的自动制图。
- **地图署名与复制**。用 `/pmag protect` 将手持地图登记为受保护原版并写入作者信息。受保护原版通过 `/pmag copy` 由作者或受信玩家复制，默认消耗对应数量的空地图；制图台会拦截受保护地图的复制。
- **预览、通知和存档**。申请提交后会排队渲染缩略图和完整预览。审核结果可在游戏内通知申请人，可选用 Webhook 发送预览就绪通知。管理员可以保存地图像素和选区方块，或从审核后台和命令恢复存档。

## 游戏内地图画中心

玩家用 `/pmag gui` 打开地图画中心。**默认使用普通 Minecraft 物品菜单**，可查看自己的地图画和审核状态、浏览已向自己共享的作品、传送到有权限的作品、修改作品名称，以及添加或移除受信玩家。菜单内也有说明与帮助和常用命令。

### 可选的 CraftEngine 贴图

1. 将仓库中的 [`craftengine/potatomapart/`](craftengine/potatomapart) 整个目录复制到 `plugins/CraftEngine/resources/`。
2. 运行 `/ce reload all` 重新生成并发布服务器资源包，确保玩家已加载资源包。
3. 在插件配置中设定 `gui.textured: true`，再执行 `/pmag reload`。开启贴图需要 CraftEngine 已启用，且当前玩家已加载资源包。

### 可选的 TrMenu 联动

在任意 TrMenu 菜单中配置点击动作，让玩家执行 `/pmag gui`，即可从服务器已有的菜单打开地图画中心。需要让地图画中心的「返回世界传送」按钮打开某个 TrMenu 菜单时，将 `gui.trmenu-return-menu` 填为目标菜单 ID，例如 `worlds`。开启贴图时，返回按钮随贴图一起显示。未配置目标菜单时，点击该按钮会关闭地图画中心。

## 用 Docker Compose 部署审核 WebUI

以下步骤适用于 **游戏服务端直接运行在 Linux 主机上**、WebUI 运行在同一台主机的 Docker 中。使用 Docker Engine 28 或更新版本及 Docker Compose v2。仓库内的 Compose 配置会启动两个容器。WebUI 负责审核员登录和页面，`backend-relay` 通过宿主机网络访问游戏插件的回环接口，再经 Unix socket 转交给 WebUI。[Docker 端口绑定说明](https://docs.docker.com/engine/network/port-publishing/)

### 1. 配置游戏插件

编辑游戏插件配置中的 `web` 项，再用 `/pmag reload` 加载。首次启动时插件会生成 `web.token`，保留这一项的实际值，后面用它连接两端。

```yaml
web:
  enabled: true
  bind: 127.0.0.1
  port: 18722
  token: "<保留插件生成的令牌>"
  public-url: "http://127.0.0.1:8722"
  legacy-query-auth: false
```

`18722` 是插件内部审核接口，`8722` 是审核员访问 WebUI 的端口。`public-url` 用于插件生成审核链接，也是 `/pmag web` 返回的地址。

### 2. 准备容器文件和私有凭据

在仓库根目录执行下面的命令。Compose 的运行目录建在仓库外。

```bash
run_dir=../potatomapartguard-webui-run
mkdir -p "$run_dir/app/web"
install -m 0644 webui/compose.yml "$run_dir/compose.yml"
install -m 0644 webui/{server.cjs,backend-relay.cjs,gallery.cjs} "$run_dir/app/"
install -m 0644 src/main/resources/web/{index.html,app.js,style.css} "$run_dir/app/web/"
cd "$run_dir"
sudo install -d -m 0700 -o 1000 -g 1001 data secrets relay

sudo bash -c '
  set -e
  IFS= read -rs -p "粘贴插件 web.token 后按回车: " token
  printf "\n" >&2
  [[ $token =~ ^[A-Za-z0-9_-]{32,128}$ ]] || exit 1
  umask 077
  printf "%s\n" "$token" > "$1"
  chown 1000:1001 "$1"
  chmod 0600 "$1"
' bash "$PWD/secrets/backend.secret"
```

`data/` 持久化审核员账户，`secrets/` 保存 WebUI 与插件共用的私有凭据，`relay/` 用于容器间通信。部署目录中的凭据和账户文件应留在主机上。

### 3. 启动并注册审核员

在 `potatomapartguard-webui-run/` 下创建 `.env`。

```dotenv
PMAG_PUBLIC_BIND=127.0.0.1
PMAG_WEB_ORIGIN=http://127.0.0.1:8722
PMAG_DOCKER_SETUP=true
```

```bash
docker compose config -q
docker compose up -d --wait
docker compose ps
curl -fsS http://127.0.0.1:8722/auth/status
```

在宿主机浏览器打开 `http://127.0.0.1:8722` 注册审核员。远程操作时，在自己电脑上用 SSH 转发，再打开同一个地址。

```bash
ssh -N -L 127.0.0.1:8722:127.0.0.1:8722 admin@server.example.com
```

注册后，将 `PMAG_DOCKER_SETUP` 改为 `false`，再次运行 `docker compose up -d --wait`。如需通过域名访问，可让同机 HTTPS 反向代理将该域名转发至 `http://127.0.0.1:8722` 并保留浏览器请求的 `Host`。把 `PMAG_WEB_ORIGIN` 和插件的 `web.public-url` 都设为实际 HTTPS 源，例如 `https://review.example.com`，再应用两边配置。浏览器访问使用的协议、主机和端口必须与 `PMAG_WEB_ORIGIN` 一致。

审核列表连接失败时，先查看 `docker compose logs --tail=100 backend-relay webui`，再确认插件已监听 `127.0.0.1:18722`、两端令牌一致，以及容器用户 `1000:1001` 可以读取凭据文件。

## 使用 WebUI 审核和销毁

1. 登录审核后台，在列表中选择申请，查看作者、范围、状态和预览，也可打开完整预览。预览尚未生成或渲染失败时，可重新渲染。
2. 预览就绪后，点击「通过审核」让作者和受信玩家按拍图规则制作地图，或点击「拒绝申请」并填写原因。被拒绝的作品仍保持区域保护，管理员可以复核后通过。在待审时也可「撤销审核」，从队列移除申请、释放选区并保留原方块，玩家可重新提交。
3. 「解除封锁」释放区域保护并保留作品。「销毁地图画」会实际修改世界，须输入 `DESTROY` 确认。后台会显示结果和销毁前的存档编号。

销毁时，插件先锁定任务并检查选区与其他受保护区域的重叠，再为申请范围内的方块和登记在该区域的地图像素创建存档。完成快照后，按 Folia 区域调度分批将方块清为空气，并将登记地图的像素清空。水平范围取自申请选区，垂直范围由 `destroy.y-min` 和 `destroy.y-max` 控制，默认覆盖世界最低到最高可建造高度，`destroy.blocks-per-tick` 控制清理速度。任务完成后，申请标记为已销毁并解除选区保护，公示同步会将其下架。管理员可用 WebUI「存档列表」或 `/pmag archive restore <存档ID>` 恢复方块和像素。恢复存档后如需重新保护并公示，应重新提交审核。

## 把已通过作品接入网站

公示页可以采用定时同步的方式。让服务器端的同步程序读取 WebUI 的只读画廊接口，筛选有预览的作品，再把公开字段和图片发布到站点。浏览器从站点自己的地址读取列表和图片。

### 1. 从服务端读取审核结果和预览

在 WebUI 运行目录创建 `secrets/gallery-reader.secret`，文件内写入随机生成的 **43 字符 Base64URL** 读取令牌。下面的命令需要 OpenSSL，文件由容器用户 `1000:1001` 读取。

```bash
sudo bash -c '
  set -e -o pipefail
  umask 077
  openssl rand -base64 32 | tr "/+" "_-" | tr -d "=\r\n" > secrets/gallery-reader.secret
  chown 1000:1001 secrets/gallery-reader.secret
  chmod 0600 secrets/gallery-reader.secret
'
```

同步程序携带 `Authorization: Bearer <画廊读取令牌>` 请求 WebUI 地址上的以下路径。该令牌独立于插件审核令牌，只能用于画廊读取。

| 方法和路径 | 用途 |
| --- | --- |
| `GET /api/gallery` | 取得已通过的作品。返回 `works` 数组，每项含 `id`、`title`、`author`、`approvedAt` 和 `hasPreview`。 |
| `GET /api/gallery/{id}/thumbnail` | 下载 PNG 缩略图。 |
| `GET /api/gallery/{id}/image` | 下载 PNG 完整预览。 |

可在运行目录用 `curl` 和 `jq` 验证接入。以下示例沿用初始化后仅在回环地址访问的配置，输出有预览的作品数量。如果你为 WebUI 配置了 HTTPS 域名，将 URL 换成该域名。

```bash
set -o pipefail
{
  printf 'Authorization: Bearer '
  sudo cat secrets/gallery-reader.secret
  printf '\n'
} | curl -fsS --max-time 15 --header @- 'http://127.0.0.1:8722/api/gallery' \
  | jq '[.works[] | select(.hasPreview)] | length'
```

仅发布 `hasPreview` 为 `true` 且两种图片均下载成功的作品。`approvedAt` 的单位为毫秒。没有作品名时可显示「地图画 #编号」。图片通过上表的地址下载，随后发布在网站自己的图片路径下。

### 2. 发布到网站并定时更新

站点可以将结果保存为静态 JSON 和图片文件，也可以用自己的只读接口返回它们。下面是一条站点列表响应示例，`thumbnailUrl` 与 `imageUrl` 均为本站相对路径。

```json
{
  "works": [
    {
      "id": 42,
      "title": "海边小屋",
      "author": "ExamplePlayer",
      "approvedAt": 1796515200000,
      "thumbnailUrl": "/map-art/42/thumb.png",
      "imageUrl": "/map-art/42/image.png"
    }
  ]
}
```

网站按列表字段渲染作品卡片，展示缩略图，点击后打开完整预览。每次同步成功后用新列表替换旧列表，同时下架已经解除封锁或销毁的作品和公开图片。跨主机部署时，可由同步程序向网站的受保护上传入口推送结果。公开列表只需返回上例字段。

## 命令与权限

主命令为 `/pmag`，别名为 `/potatomapartguard`。尖括号内是必填参数，方括号内是可选参数。在服务端控制台执行管理命令时省略开头的 `/`。

### 玩家命令

| 命令 | 作用 |
| --- | --- |
| `/pmag` 或 `/pmag help` | 查看用法。 |
| `/pmag gui` | 打开地图画中心，查看作品和操作说明。 |
| `/pmag border` | 切换地图画边界显示。 |
| `/pmag pos1` | 在地图画世界记录选区第一个角。 |
| `/pmag pos2` | 记录选区对角，提交审核并排队生成预览。 |
| `/pmag status` | 查看自己的申请编号及状态。 |
| `/pmag protect` | 给主手持有的地图署名并标记为受保护原版。 |
| `/pmag copy` | 复制主手持有的受保护原版，按聊天提示输入份数。默认需准备相应数量的空地图。 |
| `/pmag name <申请ID> <名称>` | 修改自己作品的名称。 |
| `/pmag tp <作品名或申请ID>` | 传送到自己或已向自己授信的作品。 |
| `/pmag trust <玩家ID>` | 添加受信玩家，允许对方按插件规则修改自己的区域、拍图和复制地图。兼容旧别名 `trus`。 |
| `/pmag untrust <玩家ID>` | 移除对该玩家的信任。 |
| `/pmag cancel` | 取消尚未提交的选区或当前的复制、菜单输入。 |

### 管理员命令

| 命令 | 作用 |
| --- | --- |
| `/pmag list` | 列出待审核的申请。 |
| `/pmag approve <申请ID> [备注]` | 通过待审申请，也可用于复核后通过被拒绝的申请。 |
| `/pmag reject <申请ID> [原因]` | 拒绝待审申请。 |
| `/pmag unlock <申请ID> [备注]` | 解除已通过选区的封锁。 |
| `/pmag review <申请ID>` | 将该申请重新加入预览渲染队列。 |
| `/pmag web` | 显示审核地址或后台未启动的状态。 |
| `/pmag reload` | 重载插件配置。Web 配置变更时会重新启动插件的审核接口。 |
| `/pmag destroy <申请ID> DESTROY` | 确认销毁受保护作品并清理选区方块。 |
| `/pmag archive list [地图ID]` | 查看存档，可按地图 ID 筛选。 |
| `/pmag archive save [地图ID]` | 保存指定地图。不带 ID 时，游戏内可保存手持地图，或用 `pos1` 和当前位置选区。控制台须提供地图 ID。 |
| `/pmag archive restore <存档ID>` | 从指定存档恢复地图像素或选区方块。 |

| 权限节点 | 默认 | 用途 |
| --- | --- | --- |
| `potatomapartguard.use` | 所有玩家 | 使用普通玩家命令。 |
| `potatomapartguard.admin` | OP | 使用审核、配置和存档管理命令。 |
| `potatomapartguard.bypass` | OP | 绕过地图画保护限制。 |

## 从源码构建

使用 **JDK 25** 和 **Gradle 9**。先启动一次 Folia 26.3，使启动器生成运行 JAR 和依赖目录。使用对应的绝对路径执行以下命令。

```bash
gradle build \
  -PfoliaRuntime=/path/to/server/versions/26.3/folia-26.3.jar \
  -PfoliaLibraries=/path/to/server/libraries
```

构建完成后可在 `build/libs/` 找到插件 JAR。
