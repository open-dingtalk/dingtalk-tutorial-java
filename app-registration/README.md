# Java 扫码注册示例

行为契约见仓库根目录 `CONTRACT.md` 的独立参考实现；不是已发布 SDK。运行环境为 **Java 8+ 和 Maven**，`mvn test` / `mvn -q compile exec:java` 会自动编译、执行测试或启动入口。注册实现的唯一运行时第三方依赖是固定版本 **Jackson Databind 2.18.3**（含其 Jackson 传递依赖），测试另使用 JUnit 4.13.2。HTTP 使用 JDK `HttpURLConnection` / `HttpsURLConnection`，无阿里云 SDK、Channel 或 Stream 依赖。

Java 8+ 和 Jackson 2.18.3 仅是本示例的要求，**不是 Channel SDK 的版本要求**。接入消息通道时，应按所用 Channel SDK 仓库自身的兼容性说明另行选择 JDK、SDK 版本和依赖。

## 构建与离线演示

在本目录执行：

```sh
mvn test
mvn -q compile exec:java
mvn -q compile exec:java -Dexec.args="--mock"
mvn -q compile exec:java -Dexec.args="--mock --robot-name 灵跃"
mvn -q compile exec:java -Dexec.args="--mock --robot-name 灵跃 --welcome-message 你好"
```

- 无参只显示帮助，不创建 HTTP transport，不打开浏览器，不访问生产。
- `--mock` 使用内存 transport、单调 clock 和虚拟 wait，展示 WAITING → SCANNED → SUCCESS，无网络、无真实凭据、无真实应用；不打印模拟密钥或会话码（device code 也不打印）。成功后展示带固定模拟 `source` 的 scope 补充引导链接，并明确标注 mock、未打开、未授权。注册完成后还会用返回的 device code 额外做一次只读 poll，演示 `fetchRobotName`：mock 返回「原名（已改名）」并像真实服务端一样再带一遍模拟凭据，输出时标注 mock、模拟值、非真实服务端返回。
- `--robot-name <名称>` 对 `--mock` 和 `--run` 都可用，可放在任意位置（它后面紧跟的一个参数就是名称）。`--mock` 的模拟服务端会把请求的名称当作已发布名称在 SUCCESS 里返回，未提供时返回固定的「MOCK 机器人」；完成时打印 `Robot name (mock): …`。`exec.args` 按空白切分参数，名称含空格或引号时请直接用 `java -cp` 运行或在嵌入调用里传入。
- `--welcome-message <文案>` 同样对 `--mock` 和 `--run` 都可用、位置任意、解析方式与 `--robot-name` 一致。`--mock` 会打印 mock 服务端在 begin 请求里收到的文案（已 trim），标注 mock。
- 测试全部离线。原生 HTTP 测试注入假 `HttpURLConnection`，连本地服务器也不启动；`--run` 路径只测试参数解析，不执行注册。
- Maven 下载的只有通用依赖和插件；运行测试无需服务端凭据或任何环境变量。
- `pom.xml` 显式设置 `source=8` / `target=8` 和 UTF-8，适配系统 `java` 为 8、默认 Maven 使用 JDK 24 的情况。目标 class major version 为 52；代码仅使用 Java 8 API。JDK 24 的 source/target 8 过时提示及 Maven 自身的 Unsafe 警告不代表测试失败。
- 如需用 JDK 8 同时编译和运行测试（macOS），可执行：

```sh
JAVA_HOME="$(/usr/libexec/java_home -v 1.8)" mvn clean test
```

## 运行期消息与卡片回调

注册只交付凭据，不启动消息通道，也不会自动配置回调。若宿主自行接入 Channel SDK，按所用 SDK 的接入方式处理下列运行期 topic：

| topic | 用途 |
| --- | --- |
| `/v1.0/im/bot/messages/get` | 接收机器人消息 |
| `/v1.0/card/instances/callback` | 接收互动卡片回调 |

订阅卡片回调时，在事件订阅中选择 **`OnCardAction`**，并按平台要求完成回调地址/连接的配置与验证；只写消费代码不等于已经订阅成功。`OnCardAction` 只表示卡片操作事件，不能替代机器人消息 topic。

这里仅列出上述两项运行期接入信息，**不宣称注册会自动配置 reaction、入退群、文档评论等其他事件或完整订阅模板**；需要这些能力时，按相应产品文档单独接入。

## 显式线上入口（本次未执行）

**以下命令会向生产发送注册请求，可能创建或连接应用，并由平台发送欢迎语。** 本示例本身不启动消息通道、不主动调用发送消息接口，不输出、写盘或自动使用返回凭据。请勿在 CI、共享终端或未经确认的环境运行。

```sh
mvn -q compile exec:java -Dexec.args="--run"
mvn -q compile exec:java -Dexec.args="--run STREAM"
mvn -q compile exec:java -Dexec.args="--run HTTPS https://your-callback.example/receive"
mvn -q compile exec:java -Dexec.args="--run --robot-name 灵跃"
mvn -q compile exec:java -Dexec.args="--run --robot-name 灵跃 --welcome-message 你好"
```

`--run` 会先输出线上操作提示，再在二维码回调中将经过校验的完整验证链接展示给当前终端用户，手动打开链接授权；不依赖桌面环境，也不自动打开浏览器。验证链接是会话敏感数据，只能在个人终端展示，不可转发或上传日志；服务端集成应替换为可信私有 UI 中的短同步通知。App Secret、nonce、device code 不输出。

`--robot-name` 只是在授权页上**预填**机器人名称，扫码的用户可以在页面上修改；完成后示例打印服务端在 SUCCESS 里返回的生效名称（`Robot name (effective, returned by the server): …`），服务端没有返回时提示未返回，而不是拿请求的名称顶替。机器人名称不是密钥，但它不是固定文案：终端或日志采集工具会看到它。

`--welcome-message <文案>` 设置自定义欢迎语。带它运行 `--run` 时会先提示：注册成功并发布（或审批通过）后，平台会让新机器人把这段文案发给创建人，发送失败不影响注册结果。`--run` 不会自动发起「再次 poll 查询当前名称」的额外请求，代码里留有注释说明宿主如何调用 `fetchRobotName`。

`--run` 成功后会展示一条 scope 补充引导链接，仅供操作者手动打开；示例不会自动访问、打开页面或授权。链接不含 App Secret、device code 或 scope 清单。

Ctrl-C / JVM 正常退出钩子会设置取消标志，但不保证进程被强制终止时仍能执行清理。

## 嵌入调用

`RegistrationClient.registerApp` 是独立、阻塞方法；Client 可复用，每次调用是独立会话。调用方保管并显式使用返回凭据：

```java
CancelToken cancel = new CancelToken();
RegistrationClient.Options options = new RegistrationClient.Options(
        "my-integration", "STREAM", null, 7_200_000L, 15_000L).withRobotName("灵跃").withWelcomeMessage("你好，欢迎接入！");
// 也可用 6 参构造器 new Options(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName)
// 或 7 参构造器 new Options(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, welcomeMessage)
RegistrationClient.Credentials result = new RegistrationClient().registerApp(
        options,
        cancel,
        qr -> {
            // 在可信 UI 展示 qr.url，不打印链接或用户码，不做耗时工作。
            // 字段：url、verificationUri、userCode、expiresIn、expiresAt。
        },
        status -> {
            // 可选的短同步状态通知，不包含凭据、会话码或原始失败说明。
        });
// result.clientId / clientSecret / agentId / robotCode / unifiedAppId / mode / robotName
// result.userId / corpId / deviceCode
// userId 是服务端返回的完成授权用户 staffId，corpId 是应用所属组织 corpId；
// 两者均可为 null，不从 device code 或其他字段推导，也不能替代权限页的操作者身份校验。
// deviceCode 是会话敏感信息：不要打印、记录或透传。
// 不要打印 result 的密钥字段，不要自动连接消息通道。
```

上面的空二维码回调只是集成位置示意，生产使用前必须接入真正的人机展示界面。二维码回调必需且只调用一次；状态回调可为 null，连续重复状态不重复通知，允许 SELECTING → CREATING 等切换。

`Options()` 默认 STREAM、无 source、无 outgoing URL、总超时两小时、单请求超时 15 秒、不提供机器人名称、欢迎语或 scope 回调。mode 为 null 也视为 STREAM，仅接受大写 STREAM / HTTPS。HTTPS 必须有合法 HTTPS outgoing URL，且 URL 无用户名密码；STREAM 禁止 outgoing URL。source 仅在非 null 时发送。原来的无参、5 参、6 参、7 参构造器签名、行为不变（新增的 `onScopeGrantReady` 为 null）；`withRobotName`、`withWelcomeMessage` 与 `withScopeGrantReady` 都返回其余字段相同的新 `Options`。另有末尾追加 `ScopeGrantCallback` 的 8 参构造器。

### Scope 权限补充引导（可选）

仅适用于**企业内部应用**。操作者必须登录应用所属企业，并具有该应用的管理员、所有者（owner）或协作者权限。页面只用于补充已有应用的权限，不是注册授权，也不会由本示例自动打开。

```java
String url = RegistrationClient.buildScopeGrantLink("  existing-client-id  ", "my-integration");
// https://open-dev.dingtalk.com/page/scope?clientId=existing-client-id&source=my-integration
RegistrationClient.Options withGuidance = options.withScopeGrantReady(scope -> {
    // scope.clientId、scope.source、scope.url；在可信 UI 中给操作者手动打开。
    // 这里没有 clientSecret、deviceCode，也没有任何 scopes 参数。
});
```

`buildScopeGrantLink(clientId, source)` 固定以 `https://open-dev.dingtalk.com/page/scope` 为页面地址，只含 `clientId` 和可选 `source`。clientId 为 null 或 trim 后空白时抛 `INVALID_OPTIONS`、stage=validate，且没有任何请求；非空 clientId 先 trim。两个参数都用 `URLEncoder.encode(value, "UTF-8")` 做标准 query/form 编码（空格为 `+`）。source 为 null 时省略；非 null 时原样编码，空串会生成 `source=`。函数是纯字符串构造，无网络、无自动授权。

注册时通过 8 参构造器或 `withScopeGrantReady` 设置 `onScopeGrantReady`。仅在 SUCCESS 完整结果校验完成、原状态回调成功之后同步调用一次；`ScopeGrantInfo` 的 `clientId` 使用服务端返回值，`source` 使用原注册 source（非空白时），`url` 由上述函数构造。注册 source 为 null 时，`source` 为 null、链接省略该参数；注册 source 为纯空白时不触发该回调，避免生成误导性链接。回调抛出任何 `Throwable` 都转成 `CALLBACK_ERROR`，不返回注册结果；回调后再次检查取消与预算。未提供回调时默认注册行为完全不变。

URL **不传 scope 清单**。缺少哪些权限由平台页面根据平台默认权限集、已授权权限和在途申请实时计算；默认权限集、免审/需审范围及审批流程均由平台处理，本地不穷举或推断。该回调表示「引导入口已就绪」，不表示权限已经补充完成。宿主也可对任意已有企业内部应用直接调用链接构造函数，无需重新注册。

### 机器人名称（可选）

- **含义**：`robotName` 是授权页上预填的机器人名称，用户可在页面上修改，不是最终生效名称。
- **规则**：客户端先 `trim()`；trim 后为空视为未提供，begin 请求体与之前完全一致、不含 `settings`。trim 后按 Java `String.length()`（UTF-16 code unit）计数，超过 64（`RegistrationClient.MAX_ROBOT_NAME_LENGTH`）报 INVALID_OPTIONS、stage=validate，零网络请求——服务端对同样的长度也会直接报参数错误。32 个 emoji 正好 64，33 个就会超限。
- **发送格式**：begin 请求体多一个字段 `settings`，它的值是**JSON 字符串**，不是嵌套对象：

  ```json
  "settings": "{\"defaultRobotName\":\"灵跃\"}"
  ```

  这段 JSON 文本由 Jackson 生成，引号、反斜杠、换行等控制字符都会正确转义；非 ASCII 字符按 UTF-8 发送（emoji 这类代理对可能以 `😀` 形式转义，两种形式都是合法 JSON，服务端解析结果相同）。不要手工拼接这段字符串。
- `settings` 里不发送 `defaultRobotName` 以外的键；欢迎语是独立的顶层字段，见下节。

### 欢迎语（可选）

- **含义**：`welcomeMessage` 是自定义打招呼文案。应用创建/连接成功并**发布后（或审批通过后）**，由新机器人在单聊里发给创建人。它是服务端的弱依赖：发送失败只在服务端记日志，不影响注册结果；是否发送不开放配置。不传时使用平台预配置文案或默认模板。
- **规则**：客户端先 `trim()`；trim 后为空视为未提供，begin 请求体不含 `welcome_message`，与之前完全一致。trim 后按 **Unicode 码点**计数（`String.codePointCount`，emoji 算 1 个），必须少于 500，即最多 499（`RegistrationClient.MAX_WELCOME_MESSAGE_LENGTH`）；达到 500 报 INVALID_OPTIONS、stage=validate，零网络请求——服务端对同样的长度也会直接报参数错误。注意与机器人名称的口径不同：名称按 UTF-16 code unit 计数、上限 64。
- **发送格式**：begin 请求体多一个**顶层**字段，值是普通 JSON 字符串，**不放进 `settings`**：

  ```json
  "welcome_message": "你好，欢迎接入！"
  ```

  引号、反斜杠、换行等控制字符由 Jackson 正确转义，非 ASCII 字符按 UTF-8 发送。与 `robotName` 互相独立，可同时提供：`settings` 仍只含 `defaultRobotName`。
- 本示例自身不调用任何发送消息接口，文案由平台在注册成功后发出。`--run` 带 `--welcome-message` 时会先在终端提示这一点。

### 查询当前机器人名称 `fetchRobotName`

注册成功后 `result.deviceCode` 始终存在，它是这次会话的 device code，**与 App Secret 同级敏感**：自 begin 起 7200 秒内，持有者可以重复 poll，读到 `status=SUCCESS` 和**当前**的 `robot_name`（名称实时读取，用户在后台改名后会变），响应里可能再次带上 `client_id` / `client_secret` 等凭据。`Credentials` 默认 `toString()` 已整体脱敏，device code 也不会出现在任何错误里；调用方同样不要打印、记录或透传它。

```java
RegistrationClient client = new RegistrationClient();
// 可选：需要展示「当前名称」时调用。只发一次 POST /app/registration/poll（请求体恰为 {"device_code": ...}），
// 不 init、不 begin、不重试。返回服务端当前返回的名称（原样，不 trim），缺失 / JSON null / 纯空白时为 null。
String current = client.fetchRobotName(result.deviceCode, cancel);
// 或指定单请求超时；上面的重载固定为 15000 ms。
String again = client.fetchRobotName(result.deviceCode, 10_000L, cancel);
```

错误语义（均为 `RegistrationException`，不保留 cause）：

| 情形 | code | stage |
| --- | --- | --- |
| device code 为空白、token 为 null、单请求超时参数不可用 | INVALID_OPTIONS | validate（零请求） |
| token 已取消、线程已中断 | ABORTED | validate（零请求） |
| HTTP 非 2xx（不读错误 body、不跟随重定向） | HTTP_ERROR（带 `httpStatus`） | poll |
| errcode != 0 | API_ERROR（带 `serverCode`） | poll |
| 非法 JSON、缺失/未知 status、中间态（WAITING 等）、`robot_name` 不是字符串、响应体超限 | PROTOCOL_ERROR | poll |
| status=FAIL 或 EXPIRED（如 device code 已过期） | SESSION_EXPIRED | poll |
| 网络失败 | TRANSPORT_ERROR | poll |
| 单请求超时 | REQUEST_TIMEOUT | poll |
| 请求过程中取消 | ABORTED | poll |

这是一次只读查询：失败只说明这次没拿到名称，不代表注册结果或机器人状态发生变化，也不要据此自动重试或重新注册。响应里重复出现的 `client_id`、`client_secret`、`agent_id`、`robot_code`、`unified_app_id`、`mode` 等一律丢弃，返回值和异常都不包含 device code 或任何凭据。

SUCCESS 校验 client_id、client_secret、mode 和可选字符串 ID 后才通知成功；只在请求 STREAM 且返回 mode 缺失时补 STREAM，HTTPS 必须明确返回 HTTPS。FAIL / EXPIRED 通知状态后分别抛 REGISTRATION_FAILED / SESSION_EXPIRED；未知状态为 PROTOCOL_ERROR。不返回原始 fail_reason / errmsg，不推测其他 ID。

SUCCESS 响应可带 `robot_name`（snake_case）：已发布的、实际生效的机器人名称，读取到 `result.robotName` 并按服务端原样返回（不再 trim）。以它为准，**不要用请求的 defaultRobotName 推导生效名称**。键缺失、JSON null 或纯空白时 `result.robotName` 为 null——旧会话、依赖失败、机器人下线等都可能如此，调用方必须允许 null；存在但不是字符串（数字/布尔/对象/数组）报 PROTOCOL_ERROR、stage=poll，与可选 ID 的校验口径一致。非 SUCCESS 状态绝不返回它，非 SUCCESS 响应里即使出现也一律忽略；响应里的其他未知字段同样忽略。

SUCCESS 响应还可带 `user_id` / `corp_id`，分别读取到 `result.userId` / `result.corpId`：前者是完成授权操作的用户 staffId，后者是应用所属组织 corpId。非空字符串原样保留，键缺失、JSON null 或纯空白为 null；存在但为数字、布尔、对象或数组时报 PROTOCOL_ERROR、stage=poll。它们只来自 SUCCESS 响应，非 SUCCESS 一律忽略，不从 device code 或其他字段推导；可用于定位用户和组织，但不能替代权限页的操作者身份校验。默认 `toString()` 对 Credentials 整体脱敏，不会输出这些字段。

## 时间、取消与不重试

- 内部采用单调毫秒 clock，墙钟只生成展示用 Unix 毫秒 `expiresAt`。二维码 `expiresIn` 向下取整，可能为 0，且取总预算和设备 TTL 中较早的截止时间。展示时间不是服务端到期时间的权威承诺。
- nonce TTL 从 init **发出前**起算；过期后不发 begin。设备 TTL 从 begin 发出前起算。网络、JSON 处理、回调和等待都消耗总预算。begin 后使用总截止时间与设备截止时间的较早者。
- 先完整等待 interval 再首次 poll，每个请求完成（及同步状态通知结束）后再等 interval，单会话没有并发 poll。
- `CancelToken.cancel()` 可由其他线程调用；预取消零请求。等待与 HTTP 主调用以不超过约 25 ms 的短片检查取消/deadline（实际调度延迟由操作系统/JVM 决定）；线程中断视作 ABORTED，并保留中断标志。
- 单请求预算耗尽：poll 为 REQUEST_TIMEOUT，init/begin 分别为 INIT_OUTCOME_UNKNOWN / BEGIN_OUTCOME_UNKNOWN。明确本地取消及总预算/设备预算耗尽仍为 ABORTED / TIMEOUT。nonce 本地过期为 TIMEOUT，阶段为 init 或 begin，且不伪造服务端状态；SESSION_EXPIRED 只用于服务端明确返回 EXPIRED。
- **不自动重试任何 HTTP、业务或传输错误，包括 poll。** init/begin 网络错误或请求超时代表结果未知，不可盲目重发或重新注册。poll 错误绝不触发 init/begin。
- 回调异常为 CALLBACK_ERROR；回调退出后再次检查取消及预算。Java 回调签名不提供异步返回。SDK 不会强制终止阻塞的同步用户回调；回调不返回时，超时/取消只能在其返回后观察到。终端输出或宿主 UI 通知也应保持短时。
- 本地取消、超时或回调失败**不代表服务端创建、发布或审批被撤销**，协议没有服务端取消接口。

## 原生 HTTP 的边界

固定地址 `https://oapi.dingtalk.com`，仅三个已确认 JSON POST（`fetchRobotName` 复用 poll，不新增接口）。无配置生产替代地址；mock 通过注入 transport 实现。每个连接关闭自动重定向、缓存，采用固定长度 streaming POST，避免 JDK 缓冲 POST 的透明重放；应用层不重试，也不修改全局重定向或 retry 系统属性。HTTP 非 2xx 直接报 HTTP_ERROR，不读取/传播错误 body。JSON 对象、数值 errcode=0（false 不合法）、字段类型、URL、响应体 1 MiB 上限均严格校验，拒绝重复键及 JSON 尾随内容。

网络操作在 daemon worker 中执行，主调用通过有界 Future 等待、线程 interrupt 与 `disconnect()` 尝试中止。connect/read timeout 不超过单请求剩余预算，Future 等待也覆盖 DNS、TLS、写入和持续滴流等 socket timeout 不完整覆盖的阶段。`disconnect()` 放在独立 daemon 清理线程中，避免它争抢 JDK I/O 锁阻塞调用方返回。

**不能承诺所有 JDK/操作系统都立即结束底层网络活动。** DNS、TLS、socket 写入、平台连接实现或 disconnect 可能不及时响应中断，daemon worker/清理线程可能短暂甚至长期滞留，已发请求也可能继续在服务端生效；此时主调用仍可返回取消/超时，但不等价于底层请求被撤销。中断在途请求这条路径只用可阻塞、忽略中断的假连接验证过控制逻辑，没有在真实网络上测过（2026-11-27 的线上冒烟只覆盖了请求返回之后的取消）。不要在网络严重异常时无限创建会话，应由上层限制调用并发。

## 安全错误与可测试接口

`RegistrationException` 包含枚举 `code`、安全 `stage`（validate/init/begin/poll/callback），可选数值 `httpStatus` / `serverCode`。消息只有固定分类与阶段，不包含底层异常 cause、suppressed exceptions、请求/响应、URL、errmsg、fail_reason、secret、device code、欢迎语或机器人名称。Credentials、QrInfo、ScopeGrantInfo、Options、Response 默认 `toString()` 脱敏；`robotName` 不是密钥，但同样不出现在 `toString()` 里（Credentials 仍是整体的 `Credentials[redacted]`，`deviceCode` 与密钥一同被遮盖）。显式读取字段或自行交给序列化/日志工具仍可能泄露，调用方必须妥善处理。

完整错误分类：INVALID_OPTIONS、ABORTED、TIMEOUT、REQUEST_TIMEOUT、INIT_OUTCOME_UNKNOWN、BEGIN_OUTCOME_UNKNOWN、TRANSPORT_ERROR、HTTP_ERROR、API_ERROR、PROTOCOL_ERROR、CALLBACK_ERROR、REGISTRATION_FAILED、SESSION_EXPIRED。

通过 `RegistrationClient(Transport, Clock, Waiter)` 注入离线环境。transport 应只执行一次请求，且必须遵守 `CallContext.check()` / `deadlineMillis` / `remainingMillis()` 约定，不能重试或重定向；waiter 同样必须遵守取消和截止时间。客户端不替强制阻塞且不合作的自定义 transport/waiter 开启额外抢占线程。测试覆盖参数与两种模式、所有状态和终态、重复及回退切换、回调错误/预算、nonce/device TTL、总超时/请求超时/取消、协议错误/errcode=false、无重试、凭据与错误脱敏、原生连接禁重定向/响应体上限和阻塞 I/O 控制，以及机器人名称：`settings` JSON 字符串的线上字节与往返（引号、反斜杠、换行、emoji、`<>&`）、64/65 个 code unit 与 32/33 个 emoji 的长度边界、空值不发送、`robot_name` 的缺失/null/空白/类型错误、非 SUCCESS 响应中忽略、名称不进入 `toString()` 或错误，CLI `--robot-name` 的解析与 mock 输出；欢迎语：顶层 `welcome_message` 的线上字节与往返、与 `robotName` 同时提供互不干扰、不进 `settings`、499/500 个码点与 499/500 个 emoji（998/1000 个 UTF-16 单元）的长度边界、空值不发送、begin 报 errcode 时仍为 API_ERROR 且不重试、文案不进 `toString()` 或错误；`fetchRobotName`：恰好一次 poll 且请求体只有 device code、没有 init/begin/等待/重试、返回当前名称且丢弃重复凭据、名称缺失/null/空白为 null、非字符串为 PROTOCOL_ERROR、FAIL/EXPIRED 为 SESSION_EXPIRED、中间态与未知状态为 PROTOCOL_ERROR、HTTP/errcode/JSON 校验与 poll 阶段一致、网络失败/请求超时/取消的分类、参数与预取消零请求、`deviceCode` 进入结果但被 `toString()` 脱敏；CLI `--welcome-message` 的解析、`--run` 提示与 mock 输出（含改名后的名称，且不含任何密钥或 device code）；scope 引导链接的 UTF-8 精确编码、可选/空 source、非法 clientId、成功后回调一次与时序、空白 source 处理、回调异常及取消/预算、CLI 安全输出。

## 验证范围

- **离线**：自动化测试与 `--mock` 全部通过，不访问真实接口。
- **线上冒烟（2026-11-27，未扫码）**：直接调用本实现，用真实网络走通了 init、带机器人名称与欢迎语的 begin、首次 poll 返回 `WAITING`，随后取消；没有创建应用，也没有发送欢迎语。线上返回的验证链接为 HTTPS，域名 `open-dev.dingtalk.com`，带预填的 `robotName` 参数。
- **真实注册（2026-11-27，Node.js 实现，连接已有应用）**：用户扫码并选择连接一个已有应用后，状态依次为 `WAITING → SCANNED → SUCCESS`；`SUCCESS` 响应里的凭据、`mode`、各项 ID 和 `robot_name` 被正确解析，`robot_name` 是该已有机器人的生效名称而不是预填名称；注册后用 device code 查询当前名称，返回的也是这个名称。其余三种语言没有各自再做真实注册。
- **未实测**：新建应用这条路径（`CREATING`、`PUBLISHING` 等状态，以及预填名称成为新机器人的名称）、`welcome_message` 的实际发送效果、device code 过期后的真实表现、HTTPS 模式的 begin，以及请求在途时被中断的取消。
