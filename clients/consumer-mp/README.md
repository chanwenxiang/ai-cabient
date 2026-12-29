# AI开门柜 · 消费者小程序

`@aicabinet/consumer-mp` — 消费者小程序（uni-app 一套代码双端编译：微信 `mp-weixin` + 支付宝 `mp-alipay`），面向消费者扫码开门购物。两端差异：支付宝端无微信支付分免密/服务号绑定/订阅消息，登录走支付宝授权（`my.getAuthCode`，无手机号一键授权），充值走 `my.tradePay`，结算走账户余额预授权冻结（芝麻先享未开通）；微信专属页（`pages/payout-authorization`、`pages/messages/official-account-bind`）在支付宝端由 `pages.json` 条件编译裁掉（微信 25 页 / 支付宝 23 页）。

## 页面

| 路径 | 说明 |
|------|------|
| `pages/login/login` | 登录（验证码默认，支持密码） |
| `pages/index/index` | 首页 · 扫码开门、购物车 |
| `pages/orders/orders` | 订单列表 |
| `pages/mine/mine` | 我的 |
| `pages/result/result` | 账单结果 |

TabBar：首页 / 订单 / 我的

## 开发

```bash
cd clients/consumer-mp
npm install
npm run dev:mp-weixin    # 开发
npm run build:mp-weixin  # 构建
```

用微信开发者工具导入 **`dist/dev/mp-weixin`**（开发）或 **`dist/build/mp-weixin`**（生产）。

> 改代码后若界面没变化：先停掉旧的 `npm run dev:mp-weixin`，再重新运行；微信开发者工具 **清缓存 → 全部清除 → 编译**。确认导入目录是 `consumer-mp/dist/dev/mp-weixin`，不是 `clients/uni-app`。

## 依赖

- `@aicabinet/shared-types` — DTO 类型
- `@aicabinet/shared-uni` — 二维码解析、会话状态、格式化

## 配置

- `src/manifest.json` → `mp-weixin.appid` 填入微信小程序 AppID
- 开发环境 API 由 `npm run dev:mp-weixin` 自动写入本机局域网 IP（微信开发者工具无法稳定访问 `localhost`）
- 也可手动执行：`node ../../scripts/sync-consumer-mp-api.mjs`
- 微信开发者工具：**详情 → 本地设置 → 勾选「不校验合法域名、web-view、TLS 版本以及 HTTPS 证书」**
- 请用 `npm run dev:mp-weixin` 编译开发版（不要用 build 产物测本地接口）

## 支付宝小程序（mp-alipay）

```bash
npm run dev:mp-alipay        # 开发（watch，产物 dist/dev/mp-alipay）
npm run build:mp-alipay:dev  # dev 构建（产物 dist/build/mp-alipay，注入已确认真实端 appid）
npm run build:mp-alipay      # release 构建（同目录；env 配异值 appid 直接失败，不发游客包/错账号包）
```

- 用支付宝小程序开发者工具导入 **`dist/build/mp-alipay`**（或 dev 的 `dist/dev/mp-alipay`）。
- `src/manifest.json` 的 `mp-alipay.appid=2021007118617439`（2026-12-29 用户确认归消费者真实端，公开标识非密钥；已弃用壳历史共用同值，release 覆盖壳为预期、不再要求 ACK）。`scripts/inject-alipay-mp-env.mjs` 未配 `MP_ALIPAY_APPID_CONSUMER`/`MP_ALIPAY_APPID` 时回落该值注入产物 `mini.project.json`，release 配了异值则 fail-closed，并强制 `setting.urlCheck=true`。
- 构建链内嵌门禁：`clean-alipay-mp-static-excludes`（删微信专属 `static/payscore` + `static/share-card.jpg`）、`check-mp-scoped-hash`、`check-alipay-mp-leak`（axml/app.json 不得出现微信/支付分/服务号字样）、`check-mp-release-bundle`（release 标记/回环基址/urlCheck/appid）。CI 无条件跑 `build:mp-alipay:dev` 编译门，secrets 齐备时跑 release 门。
- 包体积口径（支付宝官方）：主包与单个分包各 ≤2MB、分包总和 ≤8MB。`pages.json` 主包 6 页 + 分包 15 个 root（支付宝端），静态图主要在主包 `static/`（两张背景图约 184KB）。
- 权限/隐私声明不在代码仓内：`manifest.json`/`pages.json` 未声明 `permission`/`requiredPrivateInfos`（那是微信口径）；支付宝端实际用到的相机（扫码）、相册/相机（申诉选图）、用户标识（授权登录）须在支付宝开放平台后台按实际调用申报隐私与权限，隐私政策实体与文案以 `pages/policy/detail.vue` 内置稿 + 后端 `public-legal.json` 的 `policiesAlipay` 为准（两处同改）。
