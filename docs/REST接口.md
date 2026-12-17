# REST 接口

统一前缀 `/api`。错误使用 RFC 7807 `application/problem+json`，附加 `code` 与 `details` 字段。

```json
{
  "type": "about:blank",
  "title": "NOT_FOUND",
  "status": 404,
  "detail": "Case xxx does not exist",
  "code": "NOT_FOUND",
  "details": {}
}
```

错误码：`INVALID_REQUEST`(400)、`NOT_FOUND`(404)、`CONFLICT`(409)、`DUPLICATE_IMPORT`(409)、
`INVALID_STATE`(409)、`LIMIT_EXCEEDED`(413)、`UNSUPPORTED_MEDIA_TYPE`(415)、`INTERNAL_ERROR`(500)。

## 上下文与产品

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/context` | 模式、租户、租户标识开关（`showTenant`，来自 `app.ui.show-tenant`，默认 `false`）、数据目录、版本（`version`）、结构版本（`schemaVersion`，Flyway）、归档数据版本（`dataVersion`）、数据库产品与版本（`database`）、配置档（`profiles`）、审计开关（`auditEnabled`）、限制、界面偏好（`ui`：`issueInlineLimit` / `issuePreviewRows`）、导出默认值、产品列表、当前加载的归档（`loadedArchive`：manifest 或 `null`，用于顶栏指示器） |
| GET | `/api/products` | 运行时产品列表（含字段顺序与重名标记）；每项含 `id`、`name`，不含用户可填的代码 |
| GET | `/api/products/{id}` | 单个产品的运行时字段定义（`{id}` 为产品内部 ID）；每个字段带 `keyField`（主键列）与 `blankColumn`（由没有列名的列生成，空列），界面的字段名徽章都取自这两个标记 |

## 产品定义（产品组 → 基产品 → 产品）

**产品组**是内置集合 `_BASE_PRODUCT_GROUP` 的成员（`GET /api/meta/sets/{setId}/items` 返回的 `id` / `label` / `enabled`），
名称、排序与启用状态在元数据页面维护，出厂种子为 `MW`、`CFETS`；基产品通过成员 `id` 归属某个产品组，已停用的成员不能挂基产品（400）。
**基产品没有用户可填的代码**，内部 `id`（UUID，如 `aa5f6b6e-6a52-4a42-86cd-75220740b7ce`）
由服务端在创建时生成，用户只维护 `name`（同一产品组内唯一）与可选的 `nickName`（同一产品组内唯一，跨产品组可重名），数量不限。
`IRS`、`OIS` 等只是出厂种子数据的**名称**；接口路径、字段引用与定义导出一律使用 `id`。
**产品同样没有用户可填的代码**：内部 `id`（UUID）由服务端生成，用户只维护 `name`（同一基产品内唯一）
与可选的 `nickName`（同一基产品内唯一，跨基产品可重名），字段只能是所属基产品字段的子集。

字段视图（基产品与产品）都带 `blankColumn`：该字段由没有列名的列生成（快速字段的 `$colN`），改名为其它名称后即消失；产品摘要另带 `blankColumns`（定义里仍有空列字段，此时 `strictMatch` 强制为 `true`）。
产品摘要与运行时产品视图都带 `definitionValid`：非严格模式（`strictMatch=false`）下业务字段列名重复时为 `false`，
此时该产品不能导入（预览/导入返回 `409 PRODUCT_DEFINITION_INVALID`，`details.duplicateHeaders` 列出重复列名）。
出厂种子按名称应用该规则：名称含 `Standard` 且声明了重复列名的产品默认开启严格模式，其余产品只保留一份列名并关闭严格模式；
另有 `IRS_DUP_DRAFT`（非标准、保留重复列名、非严格）用于验证无效状态。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/catalog` | 产品组及其基产品（`{id, name, baseProducts[]}`，含字段数、产品数、`schemaHash`；组值已被删除时 `id` 为 `null`） |
| GET | `/api/catalog/search?q=&group=` | 全局搜索：基产品、产品、基产品字段、产品字段（列名 / 别名 / 标签 / 备注 / 基产品名称与别名 / 产品名称）；`group` 可选，限定产品组（返回体 `group` 回显，命中项带 `groupId` / `groupName`；界面已不再传该参数，默认跨全部产品组）。`q` 支持**限定词**：`field:`（列名与别名）、`tag:` / `tags:`（标签标识与标签名称）、`remark:`（字段备注）、`product:`（派生产品名称，基产品不会被命中）、`name:`（基产品 / 派生产品的名称与别名）；不带限定词的词同时匹配列名 / 别名 / 标签 / 备注 / 名称；多个词 AND，引号保留空格，`!` 或 `not:` 取反；命中项带 `matchedIn`（`NAME` / `NICK_NAME` / `HEADER` / `ALIAS` / `TAG` / `REMARK` / `PRODUCT`），最多 200 条 |
| GET | `/api/catalog/compare/sources` | 字段比较的选择项：全部基产品（在前）与全部产品，每项含 `type`（`BASE` / `PRODUCT`）、`id`、`name`、`groupName`、`baseName`（产品所属基产品，基产品为 `null`）、`fieldCount` |
| POST | `/api/catalog/compare` | `{leftType, leftId, rightType, rightId, compareOrder?, excludeManaged?, ignoreCase?, ignoreRequired?}`：比较两侧字段定义，**两侧各自可以是基产品或产品**（任意组合，只读，不落库）。`ignoreCase` 默认 `true`：列名配对与文本属性（列名 / 标签 / 别名 / 备注 / 校验表达式）比较时忽略大小写，置 `false` 则区分大小写（列名仍忽略首尾空白）。`ignoreRequired` 默认 `true`：**必填 / 选填的差异不计入**，置 `false` 时 `required` 作为属性差异报出（派生产品可把继承字段收紧为必填，因此默认不看它）。字段一律**按列名配对**（重名列按出现顺序配对）；`options` 回显三个开关；返回 `{left, right, options, fields[], summary}`：`fields` 每项含 `key` / `leftFieldKey` / `rightFieldKey` / `leftHeader` / `rightHeader` / `leftIndex` / `rightIndex` / `managed` / `status`（`SAME` / `DIFFERENT` / `MOVED` / `LEFT_ONLY` / `RIGHT_ONLY`）/ `attributes[]`（`attribute` 为 `header` / `valueType` / `format` / `role` / `required` / `tags` / `aliases` / `remark` / `validationExpr`，附左右可读值；`format` 按**有效格式**比较——字段没写格式时取该类型的默认格式，因此「空」与「显式默认」相同，左右取值是字典里的格式名称）；`summary` 含 `fieldsCompared` / `fieldsSame` / `fieldsDifferent` / `fieldsMoved` / `fieldsLeftOnly` / `fieldsRightOnly` / `managedExcluded`（按名称去重）/ `orderDifferent`。同一侧选择同一对象返回 400，未知类型 400，未知 id 404；`fields[]` 每行除 `leftHeader` / `rightHeader` 等外，还带两侧的字段标记 `leftKeyField` / `leftBlankColumn` / `rightKeyField` / `rightBlankColumn`（界面的主键 / 空列徽章取自这里） |
| POST | `/api/catalog/groups/{groupId}/base-products` | `{name, nickName?, description?, fieldMode?}`；`{groupId}` 为 `_BASE_PRODUCT_GROUP` 成员 ID，未知或已停用返回 400；`fieldMode` 为 `INHERIT`（默认，基产品定义字段、产品继承）或 `STANDALONE`（基产品只做归类、字段在各产品内定义），其它值返回 400，**创建后不可修改**；返回体带服务端生成的 `id` 与 `fieldMode` |
| GET | `/api/catalog/base-products/{id}` | 基产品（含 `fieldMode`）+ 字段 + 衍生产品；非继承型基产品的 `fields` 恒为空 |
| PATCH | `/api/catalog/base-products/{id}` | `{name, nickName, description, sortOrder}`；`nickName` 传 `null` 或空串表示清空 |
| DELETE | `/api/catalog/base-products/{id}` | 存在产品时返回 409 |
| POST | `/api/catalog/base-products/{id}/fields` | 字段定义，见下；非继承型基产品返回 400（字段在产品中定义） |
| POST | `/api/catalog/base-products/{id}/fields/from-headers` | `{headers:[...]}`：按 CSV 首行批量建字段（文本 / 业务字段 / 必填），已存在的列名跳过 |
| POST | `/api/catalog/base-products/{id}/fields/from-csv` | multipart `file`（CSV）：读首行列名批量建字段（`TEXT` / `BUSINESS` / 必填，序号从当前最大值续排，重复列名跳过），返回 `{created:[fieldKey...], headers:n}`；空文件或无列名返回 400；非继承型基产品返回 400 |
| POST | `/api/catalog/base-products/{id}/fields/inspect` | multipart `file` + 快速字段窗口选项：`sheetIndex`、`headerRow`（默认 1；`0` 表示文件没有列名行：选区内每一列都当作空列按 `$colN` 自动编号成字段（此时 `ignoreBlankColumns` 与列名大小写不生效），`dataStartRow` 默认为 1，列范围末端按内容取到最后一个有数据的列（Excel 取工作表元数据，CSV 取数据窗口最宽的一行））、`startColumn` / `endColumn`（默认整行）、`dataStartRow` / `dataEndRow`（默认列名行下一行 / 末尾）、`skipEmptyRows`（默认 `true`）、`trim`（默认 `true`：数据行单元格去首尾空格，列名始终去首尾空格）、`headerCase`（`NONE` / `UPPER` / `LOWER`）、`ignoreBlankColumns`（默认 `true`：忽略列名为空的列；置 `false` 则识别为 `$colN` 字段，工作簿只识别选区中间的空列，CSV 允许首 / 尾 / 中间）、`offset` / `limit`（数据预览分页，默认 20，上限 200）：只做分析、不写库。文件支持 `.csv` / `.xlsx` / `.xls`（其它扩展名 415）；返回 `{fileName, fileType, sheetName, sheetNames[], sheetIndex, headerRow, dataStartRow, dataEndRow, startColumn, endColumn, totalRows, truncated, columns[], previewColumns[], rows[][], offset, limit, hasMore, valueTypes[], defaultValueTypeId, issue}`，`columns` 每项为 `{number, header, blankState, exists, required, emptyCount, sample}`（`required` 为「自动选填」建议值：扫描范围内无空值则必填），`blankState` 为 `NONE` / `RECOGNIZED` / `IGNORED`（标记列名为空的空列以及本次读取是否识别它，随「忽略空列」开关与文件类型在每次读取时重算），`previewColumns` 为选区内的**全部**列 `{number, header, blankState}`（含被忽略的空列，供数据预览整列着色），`rows` 为第一页数据（每行与 `previewColumns` 对齐），`valueTypes` 为可选值类型（系统 + 自定义）；参数本身不合法（列名行 < 1、数据起始行不晚于列名行、结束列早于起始列、工作表不存在）返回 400，文件内容导致“找不到列名”时仍返回 200（`columns` 为空、`issue` 给出原因）|
| POST | `/api/catalog/base-products/{id}/fields/rows` | multipart `file` + 快速字段窗口选项：`sheetIndex`、`headerRow`（默认 1；`0` 表示文件没有列名行：选区内每一列都当作空列按 `$colN` 自动编号成字段（此时 `ignoreBlankColumns` 与列名大小写不生效），`dataStartRow` 默认为 1，列范围末端按内容取到最后一个有数据的列（Excel 取工作表元数据，CSV 取数据窗口最宽的一行））、`startColumn` / `endColumn`（默认整行）、`dataStartRow` / `dataEndRow`（默认列名行下一行 / 末尾）、`skipEmptyRows`（默认 `true`）、`headerCase`（`NONE` / `UPPER` / `LOWER`）、`ignoreBlankColumns`（同 `/fields/inspect`）、`offset`（必填）与 `limit`：返回数据预览的一页 `{offset, limit, hasMore, rows[][]}`（每行与 `/fields/inspect` 的 `previewColumns` 对齐，含被忽略的空列），供界面懒加载翻页 |
| POST | `/api/catalog/base-products/{id}/fields/bounds` | multipart `file` + 窗口选项：返回最后一个有数据的行与列 `{sheetName, sheetIndex, lastRow, lastColumn}`（均为 1 基）。Excel 取工作表元数据与最宽行，不转换单元格；CSV 逐条流式扫一遍，不落内存 |
| POST | `/api/catalog/base-products/{id}/fields/from-columns` | `{fields:[{header, required, valueTypeId?, format?, blankColumn?}]}`：按审阅后的列清单批量建字段（列名即名称，角色 `BUSINESS`，序号从当前最大值续排，同名列跳过，`valueTypeId` 缺省为 `TEXT`，未知值类型返回 400），返回 `{created:[fieldKey...]}`；空列表返回 400；非继承型基产品返回 400。`format` 是该列的值格式（`TYPE|pattern`），须与所选值类型匹配，省略时取该类型的默认格式；`blankColumn=true` 表示该列没有列名（快速字段的 `$colN`）：字段带上空列标记，且定义的产品立即转为严格模式 |
| PATCH | `/api/catalog/base-products/{id}/fields/{fieldId}` | 同上（全量覆盖） |
| DELETE | `/api/catalog/base-products/{id}/fields/{fieldId}` | 级联删除产品中的同名副本，返回 `removedProductFields` |
| POST | `/api/catalog/base-products/{id}/fields/reorder` | `{fieldIds:[...]}` |
| PUT | `/api/catalog/base-products/{id}/key-field` | `{fieldId}`：把该基产品的一列标记为**主键**（定义属性，与数据库主键无关），`fieldId` 为 `null` / 空表示清除；同一定义内只会有一列带 `key_flag`，并同步到派生产品的同名字段副本，随后返回基产品详情。候选限 TEXT 类型、非管理列（否则 400），字段不属于该基产品返回 404，非继承型基产品返回 400（字段在产品中定义）；保存后会重算该基产品下所有产品已有用例的 `key_value` 与搜索文本 |
| POST | `/api/catalog/base-products/{id}/products` | `{name, nickName?, description?, excludedFieldKeys}`；返回体带服务端生成的 `id`；`excludedFieldKeys` 省略即继承全部字段；名称或别名与同基产品的其他产品重复返回 `409` |
| GET | `/api/catalog/products/{id}` | 产品 + 字段（含是否继承必填） |
| PATCH | `/api/catalog/products/{id}` | `{name, nickName, description, strictMatch}`；`nickName` 传 `null` 或空串表示清空，字段为 `null` 时保持原值；产品仍持有空列字段（`blankColumn`）时传 `strictMatch=false` 返回 `409` |
| DELETE | `/api/catalog/products/{id}` | 被有效批次或用例引用时返回 409（软删的批次与用例不计入占用） |
| POST | `/api/catalog/products/{id}/fields` | 非继承型产品的**自有字段**，payload 与基产品字段相同（`fieldKey?` / `header` / `aliases` / `valueTypeId` / `roleId` / `tags` / `required` / `remark` / `sortOrder` / `format` / `validationExpr`）；基产品为继承型时返回 400 |
| POST | `/api/catalog/products/{id}/fields/from-headers` | `{headers:[...]}`：按列名批量生成自有字段（`TEXT` / `BUSINESS` / 必填），已存在的列名跳过 |
| POST | `/api/catalog/products/{id}/fields/from-csv` | multipart `file`（CSV）：读首行列名批量生成自有字段，返回 `{created:[...], headers:n}` |
| POST | `/api/catalog/products/{id}/fields/inspect` | multipart `file` + 同样的快速字段窗口选项：分析文件并回显列清单与第一页数据（不写库）；基产品为继承型时返回 400 |
| POST | `/api/catalog/products/{id}/fields/rows` | multipart `file` + 同样的快速字段窗口选项、`offset` / `limit`：返回数据预览的一页 |
| POST | `/api/catalog/products/{id}/fields/bounds` | multipart `file` + 窗口选项：返回该产品窗口的 `{sheetName, sheetIndex, lastRow, lastColumn}` |
| POST | `/api/catalog/products/{id}/fields/from-columns` | `{fields:[...]}`：在非继承型基产品的产品内按审阅后的列清单批量生成自有字段；`blankColumn=true` 时该产品自动转为严格模式 |
| PATCH | `/api/catalog/products/{id}/fields/{fieldId}` | `{required, sortOrder, tags, remark, validationExpr}`；`required=false` 只在基产品同名字段也是选填时允许（否则 `409`），`required=true` 始终允许；`validationExpr` 为 `null` 时保持原值、空串表示恢复继承基产品的表达式；**自有字段**（`baseFieldId` 为空）还可传 `fieldKey` / `header` / `aliases` / `valueTypeId` / `roleId` / `format` 修改定义，继承字段带这些字段返回 400 |
| DELETE | `/api/catalog/products/{id}/fields/{fieldId}` | 从产品中移除该字段 |
| POST | `/api/catalog/products/{id}/fields/reorder` | `{fieldIds:[...]}`，产品独立序号 1..N |
| POST | `/api/catalog/products/{id}/sync` | `{addMissing}`，同步基产品字段变化；非继承型产品没有基字段可对齐，自有字段不会被删除 |
| PUT | `/api/catalog/products/{id}/key-field` | `{fieldId}`：把非继承型产品的一列标记为**主键**，`fieldId` 为 `null` / 空表示清除；同一定义内只会有一列带 `key_flag`，随后返回产品详情。候选限 TEXT 类型、非管理列（否则 400），字段不属于该产品返回 404，继承型产品返回 400（主键随基产品）；保存后会重算该产品已有用例的 `key_value` 与搜索文本 |

字段定义请求体：

```json
{
  "fieldKey": "可选，留空由列名推导（只保留列名里的英文字母与数字，见下）",
  "header": "Rate",
  "displayName": "内部显示名（不在列表展示）",
  "aliases": ["Floating Rate"],
  "valueTypeId": "20000000-0000-4000-8000-000000000003",
  "roleId": "30000000-0000-4000-8000-000000000001",
  "tags": ["5435864a-6c33-4c12-83ff-0b41fb3bc3eb"],
  "required": true,
  "remark": "备注",
  "sortOrder": 7,
  "format": "DATE|yyyy-MM-dd"
}
```

`fieldKey` 省略时由列名自动推导：保留列名里的**字母与数字**（任意文字，因此中文列名 `金额` 直接成为 key；其余字符按断词处理，
后续字母转大写，如 `Amount (USD)` → `amountUsd`、`$Notional` → `notional`、`金额 (USD)` → `金额Usd`）；推导结果为空或
**以数字开头**时加 `field` 前缀（`2026 Amount` → `field2026Amount`），并在重名时追加 `2`、`3`…，因此任何列名（含中文、
`[]`、`()`、`$`、`%` 等）都能建出字段。显式传入的 `fieldKey` 必须匹配 `[\p{L}][\p{L}\p{N}_]{0,63}`
（以字母开头，只含字母 / 数字 / 下划线，≤64 字符），否则返回 400。

**编辑字段（PATCH）时**，`fieldKey` 省略表示**保持原 key**（改列名不会改 key）：用例的 `data_json` / `raw_json` / `formula_json`
都以 key 为键，因此改表头不会让已导入的数据失联；确实要改 key 时显式传 `fieldKey`（此时旧批次里以旧 key 存的值不再解析到该列，
由调用方负责）。

`valueTypeId` / `roleId` / `tags` 都是**枚举值的 `id`**（取自 `/api/meta/options`）：值类型必须是 `VALUE_TYPE`、
角色必须是 `FIELD_ROLE` 中已启用的取值，标签取自内置标签字典（`FIELD_TAG`，id 固定为
`10000000-0000-4000-8000-000000000003`）中已启用的取值，未知 ID 返回 400。

`format` 是可选的**值格式** `TYPE|pattern`（取自 `GET /api/meta/field-formats`），只有归一化类型
（`INTEGER` / `DECIMAL` / `DATE` / `TIME` / `DATETIME` / `TIMESTAMP` / `BOOLEAN`）可用：类型不匹配、或模式无法编译时返回 400；
省略或空串时服务端补该类型的**默认格式**（例如 `DATE|yyyy-MM-dd`、`DECIMAL|#,##0.*`），`TEXT` 与枚举类型存储为空串。
没有「自动识别」：导入时只按该格式解析，不匹配即 `TYPE_MISMATCH`。PATCH 时 `format` 为 `null` 表示保持原值；
若改值类型导致已存格式不再适用，服务端改用新类型的默认格式。
值类型可以引用另一个集合（枚举字段），导入时按被引用集合的取值校验。

`roleId` 只有两项内置取值，取值名称即 `BUSINESS`（业务字段，参与交易块映射与必填校验）与 `MANAGED`（管理字段，可选或必填，
只有声明过的管理字段才会被识别为管理列）。业务键（Trade ID）由内部 `key_flag` 标记维护，不再作为角色出现。

派生产品继承全部字段，`required` 以基产品为准：基产品必填的字段在派生产品中只能是必填（改为选填返回 `409`），
基产品选填的字段在派生产品中可保持选填，也可升级为必填；基产品把选填改为必填时，若任一派生产品的同名字段仍为选填，
`PATCH /api/catalog/base-products/{id}/fields/{fieldId}` 返回 `409` 并在消息中列出这些产品，基产品把必填改为选填不影响派生产品当前设置。
`sortOrder` 不能与同一定义中的其他字段重复（冲突返回 `409`）。

`strictMatch` 为 true 时，导入按**位置**匹配：从「定义起始列号」开始，定义区必须与产品的**全部字段**
（`BUSINESS` + `MANAGED`，按声明顺序）顺序、数量、列名完全一致，否则返回 `STRICT_ORDER_MISMATCH`
（区内出现产品未定义的列时为 `TRADE_BLOCK_NOT_CONTIGUOUS`）并拒绝该 sheet；定义区之外的列一律归为未映射列。
为 false 时按**列名**匹配：业务字段自定义起始列号起按列名匹配、已声明的管理字段按列名在整个表头匹配，
其余列为未映射列；此时产品字段列名重复会使产品定义无效（`definitionValid=false`），预览与导入返回
`409 PRODUCT_DEFINITION_INVALID`。文件侧重复列名只给 `DUPLICATE_SOURCE_HEADER` 警告，仅首个同名列参与映射。

出厂种子：`MW / IRS` 27 个字段（`Case Id`、`Remark` + 25 业务字段，交易块首列为必填的 `Report Timestamp`）、
`MW / OIS` 22 个字段（`Case Id`、`Remark` + 20 业务字段）、`MW / CCSIRS` 70 个字段（4 个 `MANAGED` 字段
`Case Id`、`Remark`、`Scenario Group`、`Priority` + 66 个业务字段，其中前 50 个为必填）。
种子版本 `6`：已有库启动时会自动把 `Report Timestamp` 补到 `MW/IRS` 基产品与其派生产品的第 3 位。
种子版本 `7`：`MW/IRS`、`MW/OIS` 的示例业务字段全部标记为必填（对齐上一版「派生产品业务字段恒必填」的实际行为），
已有库启动时同步基产品与其派生产品副本的 `required_flag` 并重算 `schema_hash`；`MW/CCSIRS` 的 50 必填 / 16 选填模板保持不变。

## 元数据

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/meta/sets` | 集合及其枚举值；集合含 `id`（UUID，系统生成）/ `name`（**不含分组前缀的显示名**）/ `storedName`（真正存库的名称，带分组前缀）/ `nickName` / `description` / `builtIn`（系统集合与内置集合为 `true`）/ `type`（`VALUE` / `FORMULA` / `TAG` / `VALIDATION` / `FORMAT` / `SYSTEM`）/ `kind`（界面「内容类型」：系统集合一般仍返回 `VALUE`，值格式字典 `$FIELD_VALUE_FORMAT` 返回 `FORMAT`）/ `valueTypeLinked`（是否已通过「作为字段值类型」开关链接为字段值类型）/ `valueTypeUsage`（该值类型被多少条字段定义使用，界面据此锁定开关）/ `groupId` / `groupName` / `groupPrefix`（所属分组，未分组时三者均为 `null`，系统集合与内置集合恒为 `null`）；返回顺序固定为「系统集合 → 内置集合 → 自定义集合」，组内按 `sortOrder`、`name`；内置集合 `_FIELD_VALUE_TYPE`（`10000000-0000-4000-8000-000000000004`）、`_BASE_PRODUCT_GROUP`（`…0005`）与 `_META_SET_GROUP`（`…0008`）由种子创建、默认为空；系统集合 `$FIELD_VALUE_FORMAT`（`…0006`）由种子写入 58 个预置格式（每次启动按代码顺序重排，默认格式在最前；`TIMESTAMP` 的成员内容为 `s` / `ms`），`content` 即 `TYPE|pattern`，成员只读；枚举值含 `id` / `label` / `nickName` / `refSetId` / `content` / `ruleType` / `severity` |
| GET | `/api/meta/set-groups` | 元数据集合分组：`[{id, name, prefix, sortOrder, enabled, setCount}]`，来自内置集合 `_META_SET_GROUP` 的成员（`id` 即成员 id、`name` 即成员名称、`prefix` 是成员内容规范化后的前缀、`setCount` 是该分组下的集合数） |
| GET | `/api/meta/search?q=` | 元数据全局搜索：`{query, total, sets:[{setId, name, storedName, kind, groupName, system, builtIn, matchedIn, snippet}], members:[{setId, setName, itemId, label, setKind, matchedIn, snippet}]}`。`q` 是空格分隔的词，全部命中才算命中（AND）；限定词 `name:`（集合名称，含存储名）/ `member:`（成员名称）/ `remark:`（成员备注），不带的词同时搜三者；引号保留空格，`!词` 或 `not:词`（也可写成 `not:member:词`）取反；`matchedIn` 为 `name` / `member` / `remark`；集合 100 条、成员 300 条上限；空查询返回空结果 |
| GET | `/api/meta/tags` | 可作批次标签的文本：内置标签字典（`FIELD_TAG`）与所有 `TAG` 集合中已启用的取值，取**名称**（`V26__meta_item_name_is_value` 之后标签集合不再存 `content`），忽略集合名 |
| GET | `/api/meta/options` | 字段编辑器使用的字典：`{valueTypes: {id, name, type, items:[…]}, roles: {…}, tags: [{id, label, …}]}`；`valueTypes.items` 是系统 `$FIELD_VALUE_TYPE` 与内置 `_FIELD_VALUE_TYPE` 的**并集**（系统 8 个在前：`TEXT` / `INTEGER` / `DECIMAL` / `DATE` / `TIME` / `DATETIME` / `TIMESTAMP` / `BOOLEAN`，自定义值类型按 `TEXT` 解析），`roles` 是角色系统集合，`tags` 是标签取值数组 |
| GET | `/api/meta/field-formats` | 字段值格式总集，按值类型分组：`[{type, label, defaultSpec, formats: [{label, spec, note}]}]`；`type` 是**值类型 id**（与字段的 `valueTypeId` 对应），`spec` 是可以直接写进字段 `format` 的 `TYPE|pattern`，`defaultSpec` 是该类型的默认格式（字段没带格式时服务端补它），`note` 是字典成员的备注（界面显示为「名称 (备注)」）；只返回归一化类型（`INTEGER` / `DECIMAL` / `DATE` / `TIME` / `DATETIME` / `TIMESTAMP` / `BOOLEAN`），`TEXT` 与枚举类型不出现。字典只有系统集合 `$FIELD_VALUE_FORMAT`（只读、由代码生成），新增格式是代码改动 |
| GET | `/api/meta/rules` | 所有 `VALIDATION` 集合的启用规则（`id` / `label` / `content` / `ruleType` / `severity`），字段编辑器用作规则提示（插入的是 `id`） |
| POST | `/api/meta/rules/test` | `{expression, text}` → `{valid, matched, message, problems}`；编译并求值字段表达式（`AND` / `OR` / `NOT` / 括号，叶子是规则 `id`） |
| POST | `/api/meta/rules/match` | `{ruleType, expression, text}` → `{valid, matched, message}`；编译单条规则并与文本做全匹配，供规则编辑器即时测试。表达式长度上限 300 字符、样本文本上限 4000 字符（超出时 `valid=true, matched=false` 并在 `message` 说明），且拒绝「在已含 `*`/`+`/`{m,}` 的分组上再加重词」的写法（如 `(.*a){14}`、`(a+)+`），这类嵌套量词会指数级回溯 |
| GET | `/api/meta/sets/{setId}/items` | 单个集合的枚举值（批量更新对话框按集合取新值时使用）；返回值带 `readonly`，为 `true` 表示该取值不可编辑 / 删除——**系统集合的每个成员都是 `true`**（集合整体只读），内置集合里被业务处理依赖的取值也是 `true`；界面据此不提供编辑 / 删除 |
| POST | `/api/meta/sets` | `{name, nickName?, description?, sortOrder?, type?, asValueType?, groupId?}`（界面的新增 / 编辑集合对话框既不再提供 `nickName`，也不提供 `groupId`——分组由当前页签决定，接口仍接受这两个字段）；`groupId` 指向 `_META_SET_GROUP` 的一个成员（不存在返回 400），存储名 = 分组前缀 + `name`（超过 64 字符返回 400），`name` 的唯一性按存储名在整个租户内判断，因此同一显示名可以出现在不同分组；`asValueType=true` 时在内置集合 `_FIELD_VALUE_TYPE` 中创建同名链接成员（`ref_set_id` 指向新集合），使集合成为可选的值类型——仅 `type=VALUE` 允许（否则 400），名称须与 `$FIELD_VALUE_TYPE` / `_FIELD_VALUE_TYPE` 的其它成员都不同（忽略大小写，冲突返回 409，集合也不会被创建）；`id` 由服务端生成（UUID）；`name` 必须是**标识符风格**（只能含字母 / 数字 / `_` / `$`，≤ 64 字符；普通集合必须以字母开头，`$` 前缀留给系统集合、`_` 前缀留给内置集合，违规返回 400）、租户内唯一，`nickName` 租户内唯一（忽略大小写，空串按未设置处理，冲突返回 409）；`type` 缺省为 `VALUE`，只接受 `VALUE` / `FORMULA` / `TAG` / `VALIDATION`（`SYSTEM` 与 `FORMAT` 由代码维护，传其它值返回 400），`sortOrder` 省略时追加到末尾 |
| PATCH | `/api/meta/sets/{setId}` | 更新集合（含 `type`）；`name` 规则同创建（标识符风格、≤ 64 字符；普通集合以字母开头，内置集合必须保持 `_` 前缀，`$` / `_` 前缀不可用于普通集合）；`sortOrder` / `type` / `asValueType` 为 `null` 时保持原值，`nickName` 传 `null`/空串表示清空；`groupId` 传 `null` 表示保持原分组（界面编辑集合时即如此）、传空串表示移出分组，换分组或改前缀会**改写该集合的存储名**（按新分组前缀重新拼接，冲突返回 409），系统集合与内置集合不接受 `groupId`；`asValueType=true` 创建链接成员（与创建同样的重名与类型校验）、`false` 删除链接成员（该值类型已被字段使用时返回 409）；已链接的集合改名会同步成员名称，改内容类型返回 409；**系统集合**（`type=SYSTEM`，如 `$FIELD_VALUE_TYPE` / `$FIELD_ROLE_TYPE`）一律返回 409；**内置集合**可改名称 / 说明 / 排序，改内容类型返回 400 |
| DELETE | `/api/meta/sets/{setId}` | **系统集合**（值类型与角色类型）与**内置集合**（`_FIELD_VALUE_TYPE` / `_BASE_PRODUCT_GROUP`）返回 400；被其他集合的取值通过「引用集合」指向、集合内任一取值被字段定义使用、或（`VALIDATION` 集合）规则被字段表达式引用时返回 409；已链接为字段值类型且该值类型被字段使用时同样返回 409（未使用时集合与其链接成员一并删除）。标签字典与示例枚举集合是种子写入的示例数据，已标记为非内置，可改名或删除 |
| POST | `/api/meta/sets/{setId}/items` | `{label, nickName?, refSetId, sortOrder, enabled, remark, content, ruleType}`；`id` 由服务端生成（UUID）；**系统集合**返回 409；`refSetId` **只接受同类型的自定义集合**——指向系统集合或内置集合（`$…` / `_…`）、指向**其它类型**的集合（如值集合成员引用规则集合）、指向自己所在的集合、目标不存在，均返回 400，引用链绕回自身（`A→B→A`）返回 **409 `Circular reference`**；`label`（名称，值 / 标签集合中即写入值）同一集合内唯一、`nickName` 同一集合内唯一（忽略大小写，冲突返回 409）；写入内置值类型集合 `_FIELD_VALUE_TYPE` 时名称还不能与任一值类型成员重名（忽略大小写，返回 409），且 `refSetId` 必须为空（链接成员由集合的开关维护，返回 400）；`content` **只在**公式集合（`FORMULA`，须以 `=` 开头）、校验规则集合（`VALIDATION`，`ruleType` 为 `REGEX` / `WILDCARD`，编译失败返回 400）与分组字典 `_META_SET_GROUP`（内容即分组前缀：仅字母、最多 15 个、自动补 `_`、跨分组唯一，冲突 409）中保存，`VALUE` / `TAG` 集合传入的 `content` 会被忽略并固定为空；`severity` 为 `WARN`（默认）/ `ERROR`，其他值返回 400，非 `VALIDATION` 集合恒为 `WARN`）；`sortOrder`/`enabled` 省略时追加、默认启用；序号重复返回 409 |
| PATCH | `/api/meta/sets/{setId}/items/{itemId}` | 更新枚举值（含 `label` / `nickName` / `content` / `ruleType` / `severity`，`content` 同样只对公式与校验规则集合生效）；`sortOrder` / `enabled` 为 `null` 时保持原值，序号重复返回 409；**系统集合**的取值一律返回 409；内置的必须取值（值类型的 7 个类型与角色的 2 个取值，`readonly=true`）不可编辑，返回 409；`_FIELD_VALUE_TYPE` 中由「作为字段值类型」开关生成的链接成员（`refSetId` 非空）不可编辑，返回 409（删除它即关闭开关，见下一条） |
| POST | `/api/meta/sets/{setId}/items/reorder` | `{itemIds:[…]}`：按给定顺序重写整个集合的成员序号（1..N），`itemIds` 必须与库内成员一一对应（缺项、多项或重复返回 400）；**系统集合**返回 409 |
| POST | `/api/meta/sets/{setId}/items/batch` | `{text:"需要粘贴的多行文本"}`：**每行一个成员**，返回 `{created:[…], skipped:[…]}`（均按粘贴顺序，`skipped` 是集合里已有同名成员或本段文本里重复出现的行）。逐行 `trim`、空行忽略；同名判定忽略大小写（与单个新增的唯一性一致），重复不报错而是计入 `skipped`；新成员按粘贴顺序追加到集合末尾并默认启用，别名 / 引用 / 备注 / 内容留空。只接受**名称即值**的集合（`VALUE` 与 `TAG`），公式 / 校验规则 / 格式集合返回 400（成员还带内容，只给名称填不满），分组字典 `_META_SET_GROUP` 同样返回 400；系统集合返回 409；文本为空返回 400，单次超过 500 行返回 413；某行超过名称长度上限（200 字符）返回 400 |
| DELETE | `/api/meta/sets/{setId}/items/{itemId}` | 被字段定义引用时返回 409（标签按「引用该标签的字段数」计数）；**系统集合**的取值与上面列出的必须取值同样返回 409；`_FIELD_VALUE_TYPE` 的链接成员可以删除，删除即关闭对应集合的「作为字段值类型」开关（该值类型被字段使用时返回 409） |

集合与枚举值的每次改动（新增 / 改名 / 停用 / 删除 / 调整顺序 / 批量添加）完成后，服务端会重算该租户所有基产品与产品的
**定义指纹**（`schema_hash`，枚举成员属于指纹的一部分）并清空运行时产品缓存，因此新增或删除一个枚举成员立刻影响导入预览、
导入与字段校验——不需要重启，也不会拿退役的取值继续校验；已有批次的指纹随之变化，界面会提示「产品定义已变更」。

## 定义备份与还原

两个范围：`scope=PRODUCT`（产品组 / 基产品 / 基产品字段 / 产品 / 产品字段）与 `scope=META`（集合与枚举值）。
集合、枚举值与基产品的可写列都包含 `nick_name`（别名），留空即无别名；导入时该列参与差异比较，
因此导出的文件原样回灌始终是 `UNCHANGED`。

业务键（文件的一行如何对应库里的定义）：集合 = `id`；枚举值 = `set_id` + `id`；产品组 = `id`；基产品 = `id`；
基产品字段 = `base_id` + `field_key`；产品 = `id`；产品字段 = `product_id` + `field_key`。
基产品行同时带 `group_id` 与 `group_name`：导入时优先按 `group_id` 找现存成员，找不到再按名称匹配，名称也不存在则用该名称新建成员。
集合 / 枚举值 / 基产品的 `id` 是系统生成的 UUID：导出写出、回灌时原样匹配，新行留空即由服务端生成。
字段上的引用列同样是 ID：`BASE_FIELD.value_type_id` / `role_id` / `tags`、`PRODUCT_FIELD` 的同名列，
以及 `validation_expr` 里的规则 `id`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/definitions/export?scope=PRODUCT\|META&format=xlsx\|sql` | 以附件下载整份定义。`xlsx` 每个表一个 sheet（首行为列名），是可再导入的格式；`sql` 为可重放的备份脚本（注释头 + 事务 + 限当前租户的 `DELETE` + 保留 ID 的 `INSERT`，产品组用 `MERGE INTO meta_item`）。未知 scope / format 返回 400 |
| POST | `/api/definitions/import/preview?scope=…` | multipart 上传 `xlsx`，只做预检不写库：返回 `planId` / `scope` / `fileName` / `createdAt` / `counts`（`ADD` / `CONFLICT` / `UNCHANGED` / `INVALID` / `TOTAL`）/ `rows`（每行 `table` / `key` / `status` / `messages`）/ `notes`。缺少 sheet、缺少键列、非工作簿文件返回 400；预检结果在服务端保留 30 分钟 |
| POST | `/api/definitions/import/{planId}` | `{mode}`：`MERGE_OVERWRITE`（默认，写入新增并覆盖冲突）、`MERGE_SKIP`（只写新增，冲突保留）、`FULL_RESTORE`（先清空该范围，再写入文件内容；`META` 范围保留必须取值）。返回 `created` / `updated` / `skipped` / `invalid` / `deleted` / `notes`；未知或过期计划返回 404，未知模式返回 400 |
| DELETE | `/api/definitions/import/{planId}` | 放弃预检结果 |
| GET | `/api/definitions/import/{planId}` | 读取仍有效的预检结果 |

预检分类规则：`ADD` = 业务键不存在；`CONFLICT` = 同键已存在且可写字段不同（产品组 / 基产品 / 字段 / 产品 / 集合 / 枚举值各自比较各自可写列，产品改挂基产品视为无效）；`UNCHANGED` = 完全一致；`INVALID` = 缺必填、引用不存在（产品组 / 基产品 / 产品 / 集合 / 值类型 / 角色 / 标签）、文件内键重复、产品字段在基产品中无对应字段、校验表达式编译失败、必须取值被修改。无效行不写入，其余行照常导入。

## 上传与向导

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/uploads` | multipart `file`，返回 `uploadId` 与 sheet 画像 |
| GET | `/api/uploads/{id}` | 当前画像 |
| POST | `/api/uploads/{id}/preview` | 传 `{sheetIndex, productId, headerRow, tradeStartColumn, tradeEndColumn, dataStartRow, dataEndRow, sampleLimit, sampleOffset, delimiter, lineEnding, columns, ignoreBlankColumns, includeHeaders}`，返回布局、列分配、当前页行、问题列表。`ignoreBlankColumns`（默认 `true`）决定列名为空的列怎么办：忽略时该列以 `kind=IGNORED`（`blank=true`）列在分配里但不参与导入；读取时严格模式按位置匹配（`kind=TRADE` + `blank=true`），非严格模式保持 `kind=UNMAPPED` + `blank=true`。严格模式产品在忽略空列时不会用空列占位，定义区域会变窄并报 `STRICT_ORDER_MISMATCH`（需取消勾选才能导入）；读取空列时自动识别的起始列会把列名行里首个有名列之前的空列计入。`includeHeaders`（默认 `true`）为 `false` 时按**文件没有列名行**处理：`headerRow` 视为 0 并被忽略，`dataStartRow` 默认 1，选区里每一列都按空列读取（严格模式产品按位置匹配 `kind=TRADE` + `blank=true`，非严格模式产品返回 `valid=false`、`layout=null` 并在 issues 中给出 `TRADE_BLOCK_NOT_FOUND`「no header row」），预览表头为空串（前端显示 `—`），`ignoreBlankColumns` 不再起作用 |
| POST | `/api/uploads/{id}/preview/rows` | 同上参数（含 `ignoreBlankColumns`、`includeHeaders`），只返回**一页**数据行：`{sheetIndex, productId, offset, limit, totalRows, rows, issues}`。向导翻页条用它浏览整份文件，`sampleOffset` 为页首行的偏移，`totalRows` 是表头以下的数据行数，越界时 `rows` 为空 |
| GET | `/api/uploads/{id}/sheets/{index}/raw?rows=20&offset=0[&delimiter=…&lineEnding=…&columns=…]` | 原始单元格（含公式）。未选择产品时向导用它做纯数据预览，不做字段映射；`offset` 为按 sheet 行跳过的行数，响应带 `rows`（每项 `row` 为 sheet 行号）/ `totalRows`（整张 sheet 行数）/ `offset` |
| GET | `/api/uploads/{id}/sheets/{index}/bounds?headerRow=1[&delimiter=…&lineEnding=…&columns=…]` | 最后一个有数据的行 / 列（用于「结束列」「数据结束行」的尾标按钮）：`{sheetIndex, lastRow, lastColumn, headerRow}`，行列均为 1 基；Excel 取工作表元数据与最宽行，CSV 流式扫一遍，都不物化单元格 |

`delimiter` / `lineEnding` 只对分隔符文件（CSV）生效，缺省或 `AUTO` 表示自动识别（Excel 忽略这两个参数）：

- `delimiter`：字段分隔符，接受 `,` `;` `\t`（或 `TAB`）`|`，其它值返回 400 `Unsupported delimiter`。
- `lineEnding`：**记录分隔符**，接受 `CRLF` / `LF` / `CR`（也可直接给 `\r\n` / `\n` / `\r`），
  缺省或 `AUTO` 表示任意换行都结束一条记录；显式指定时，**另一种换行**留在单元格内容里
  （例如选 `CRLF` 时单元格内单独的 `LF` 是内容而不是记录边界），其它值返回 400 `Unsupported line ending`。
- 引号内的换行永远不断行；两个选项改变的是记录的切分，因此同一个文件在不同选项下的行数 / 列数可以不同，
  向导左侧 Sheet 列表的行列数会随选项刷新。

`columns` 是预览要读取的源列，逗号分隔的 **1 基列号**、按显示顺序给出（例如 `3,1,5`），缺省或空值表示读取全部列：

- 服务端只把这些列读进预览表（`RawTable.selectColumns`）并按给定顺序排列，因此列分配、交易块识别与字段校验都只针对它们，
  未选中的必填字段会出现在 `layout.missingFields` 里；
- 行号仍是 sheet 行号，行数不受影响；`bounds` 的 `lastColumn` 返回所选列数，供「结束列」按钮使用；
- 数字重复时保留首次出现的位置，`0` 或非数字返回 400 `Unsupported column number '…'`；
- 只作用于预览端点，`POST /api/imports` 仍按文件全部列写入。

`tradeEndColumn` 为读取窗口的最后一列（0 或省略表示直到最后一个有表头的列），窗口之外的列不参与映射与预览；
`dataEndRow` 为最后一行数据（0 或省略表示直到表尾），预览页与问题统计都按该窗口计算。

`sampleLimit` 为每页行数（上限 500，0 表示服务端默认），`sampleOffset` 为页首偏移（负数按 0 处理）；
翻页时只读取该窗口的行，`totalRows` 始终是整张 sheet 的数据行数，与页大小无关。
样本行的 `row` 是 **sheet 行号**（表头行为 1，数据行从表头下一行开始），问题项的 `row` 与之一致。

选择产品后，预览还会追加**字段值校验**告警：失败单元格对应的 `issues` 项为
`{"level":"WARN","code":"VALIDATION_FAILED","fieldKey":"tradeId","row":4,"message":"Value 'X' of 'Trade ID' does not match the rule ..."}`，
`fieldKey` 使向导单元格着色。`level` 取决于规则的严重级别：`WARN` 只提示（单元格标黄，**不阻断导入**），
`ERROR` 使该行无效（单元格标红，提交时该行被拒绝，`invalid` 计数加一）。

每个样本行还返回 `rawTexts`（`{"data":{字段Key:原文},"managed":{存储键:原文}}`）：导入时的单元格原始文本，
预览表按它显示，导入后同样的文本进入 `test_case.raw_json` 并用于校验、对比、记录 ID 与导出。

预览还会标记**值首尾有空格**的单元格：样本行的 `padded` 是这些单元格的键（交易字段与管理列用字段 `key` / 存储键，
未映射列用**表头**；空串或纯空白的单元格不算），问题列表追加一条
`{"level":"WARN","code":"SURROUNDING_SPACE","message":"2 cell(s) have leading or trailing spaces: Trade ID ×1、Notional ×1"}`，
按列汇总计数、一页一条，不阻断导入。首尾空格不会被裁掉：原文照旧进入 `raw_json`，因此会参与记录 ID、对比与导出，
向导用虚线标注并给出带引号的原文提示。`/preview/rows` 的汇总只统计**当前这一页**返回的行。

`preview` 响应要点：

```json
{
  "upload": { "uploadId": "...", "fileName": "cases.xlsx", "sheets": [ ... ] },
  "sheetIndex": 1,
  "productId": "bdb856a8-b05d-443d-8a3b-acdd3cdce133",
  "productName": "CCSIRS Standard",
  "preview": {
    "valid": true,
    "issues": [ { "level": "WARN", "code": "DUPLICATE_HEADER_MAPPING", "message": "..." } ],
    "layout": { "headerRow": 3, "dataStartRow": 4, "tradeStartColumn": 3, "tradeEndColumn": 10,
                "lastColumn": 11, "blockContiguous": true, "missingFields": [ ... ] },
    "sampleRows": [ { "row": 4, "values": { "tradeId": "IRS-9001" }, "formulas": { "notional": "=1000000*1" } } ],
    "stats": { "dataRows": 3, "mappedTradeColumns": 8, "managedColumns": 3, "sampleInvalidRows": 0 }
  }
}
```

## 导入与任务

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/imports` | `{uploadId, sheets:[{sheetIndex, productId, headerRow, tradeStartColumn, dataStartRow, dataEndRow}], force, includeManagedColumns, includeUnmappedColumns, ignoreBlankColumns, includeHeaders, stopAtEmptyRow, stopAtFirstError, taskName, delimiter, lineEnding}`；`includeHeaders`（默认 `true`）为 `false` 时按无列名行的文件导入（`headerRow` 视为 0、数据从第 1 行开始、选区每一列按空列读取，只有严格模式产品可按位置匹配）；`taskName` 可选：先按**任务 ID** 查找，再按**任务名**（忽略大小写）查找，命中时本次批次**并入该任务**（不新建任务，仅累加 `sheet_count` / `batch_count` / `total_rows` / `invalid_rows`，源文件不变，状态重新落定为最终值，不会停留在 `RUNNING`）；形如 36 位 UUID 但不存在的值返回 404（不会被当作任务名）；任务删除是硬删，名称随之释放可再次使用；空值沿用默认命名（`Untitled` / `Untitled N`）；响应含 `taskName`、`productName` 与 `joined` 标记是否并入了已有任务 | |

`includeManagedColumns` 默认 `true`：是否把已声明管理列的取值写入 `managed_json`。
`includeUnmappedColumns` 默认 `false`：是否把未映射列的取值写入 `extras`。关闭时对应列的公式也一并丢弃
（公式键与被丢弃的列一一对应）。两个开关只影响落库内容，不影响预览与列归类。

`delimiter` / `lineEnding`（仅分隔符文件）与预览接口同义，缺省或 `AUTO` 为自动识别；
提交时必须与预览时选的一致，否则按另一套切分入库（单元格内的换行、含分隔符的值都会随之变化）。

`stopAtEmptyRow` 默认 `false`：遇到空行（整行单元格为空）时停止处理该 sheet，并追加 `IMPORT_STOPPED` 警告；
关闭时跳过空行继续。`stopAtFirstError`（界面「遇错误继续」取消勾选）默认 `true`：遇到错误行时**在该行之前**停止——
该行及其后的行都不导入，该行的具体错误仍写入 `issues`，另追加 `IMPORT_STOPPED` 警告。错误行包括字段校验
失败的行，以及在开启 `app.import.reject-duplicate-key` 后因 Trade ID 在本 sheet 内重复被拒的行。
关闭时逐行继续，被拒行计入 `invalidRows`。

导入结果（`ImportResult.issues`）只保留需要处理的问题：预览阶段已经展示过的列映射提示
（`UNMAPPED_TRADE_COLUMN`、`DUPLICATE_HEADER_MAPPING`、非严格模式的 `TRADE_BLOCK_NOT_CONTIGUOUS`）不再重复。
`DUPLICATE_IMPORT` 只针对「同一个 upload 的同一个 sheet 被提交两次」；重新上传同一份文件属于新批次，不提示。
`KEY_DUPLICATE` 只在**同一 sheet 内**业务键重复时提示，不再与历史批次比较。

导入会把工作簿（`xlsx` / `xls`）复制一份不可变基线到
`data-root/tenants/{tenant}/batches/{batchId}/source.{ext}`，用于导出时重算公式；CSV 不产生基线。
基线只写一次、读取时校验 `sha256` 与批次记录一致，复制失败时导入结果给 `BASELINE_MISSING` 警告但不阻断导入。
| GET | `/api/tasks` | 分页：`product`（基产品名称或基产品 `id`，匹配该任务任一批次产品的基产品）、`q`（源文件名 / 任务 ID / 任务名称 / 基产品）、`from` / `to`（创建日期，`yyyy-MM-dd`，含首尾，按展示时区解释）、`sort=created\|name\|batches\|rows\|invalid\|duration`（可加 `_asc` / `_desc`，缺省按创建时间倒序）、`page`、`size`；返回项含 `name`（任务名称）、`batchCount`（批次数）、`baseProducts`（关联批次的基产品名称）、`sourcePath`（服务端文件位置）、`sourceExists`（文件是否仍在磁盘上） |
| PATCH | `/api/tasks/{id}/note` | `{note}`：设置或清除任务备注（最多 2000 字、支持多行），返回 `{id, note}` |
| PATCH | `/api/tasks/{id}/name` | 重命名任务：`name` 去空白后非空、≤256 字符、租户内唯一；重名返回 `409 CONFLICT` |
| GET | `/api/tasks/summary` | 各状态任务数：`RUNNING` / `SUCCEEDED` / `PARTIAL` / `FAILED`（恒返回，无数据为 0；**没有 `PENDING`** —— 导入是单事务，排队态不可观测）：支持与列表相同的 `kind` / `product` / `q` / `from` / `to` 过滤，但**忽略 `status`**——每张卡片报的就是「点它之后列表的总数」，两者可逐一核对 |
| GET | `/api/tasks/{id}` | 任务 + 批次 + 问题明细；任务对象含 `sourceName`、`sourceSha256` 与 `sourceMd5`（导入时按文件内容计算的 MD5，历史任务可能为 `null`）。**同名任务被追加导入时**（见 `POST /api/imports` 的 `taskName`），`status` / `message` / 问题明细 都随追加结果更新：追加后任务重新变干净（`SUCCEEDED`）时旧的失败说明与旧问题会一并清除，仍为 `PARTIAL` / `FAILED` 时旧问题保留并追加本次的问题（按 `app.limits.max-issue-details` 截断保留最新条目） |
| GET | `/api/tasks/{id}/batches` | 任务下批次 |
| DELETE | `/api/tasks/{id}` | **硬删**（不可恢复）：任务、其全部批次（含克隆与已单独删除的批次）、这些批次的用例、这些批次的导出记录与归档 CSV 一并删除；同时断开 `external_job_case` / `external_output.imported_batch_id` 引用，并删除工作簿基线目录与该任务独占的上传文件（上传仍被其它批次引用时保留） |

任务状态：`RUNNING` → `SUCCEEDED` / `PARTIAL`（有无效行或某 sheet 失败）/ `FAILED`（导入是单事务，外部看不到排队态）；任务删除后记录不再存在（硬删）。

## 批次与用例

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/batches` | `product`（产品名称或产品 `id`）、`q`（**搜索表达式**，只接受限定词 `name:` / `file:` / `sheet:` / `desc:` 与纯文本：限定词把子串匹配收窄到该字段，纯文本在源文件 / Sheet / 备注 / 标签 / 产品 / 批次 ID / 批次名称中查找；取值一律按**子串匹配并忽略大小写**，不做运算符解析，空格分隔为 AND，`!` / `not:` 取反，含空格用双引号；带限定词或取反时在内存中对整批过滤，`total` / 分页 / 分面依然准确）、`kind`、`status`、`tags`（逗号分隔的标签，兼容旧参数 `tag`）、`tagMode=ANY\|ALL`（`ANY` 默认命中任一标签，`ALL` 需全部命中）、`favorite`、`pinned`、`from` / `to`（创建日期，含首尾）、`sort=created\|rows`（可加 `_asc` / `_desc`，缺省创建时间倒序；其它取值一律回退到创建时间）、`includeDeleted`、`includeExternal`、`page`、`size`；返回项含 `productId` / `productName`（产品内部 ID 与名称）、`favorite`、`pinned`、`tags` |
| GET | `/api/batches/facets` | 与列表同样的筛选参数；返回 `total` / `favorite` / `pinned` 与 `products` / `kinds` / `statuses` / `tags` 各维度计数（每个维度按其余筛选条件统计） |
| GET | `/api/batches/dock` | `limit`（默认 12，≤30，置顶优先再按时间倒序）、`includeDeleted`，供控制台停靠栏使用 |
| GET | `/api/batches/{id}` | 批次详情（含 `activeCases`） |
| PATCH | `/api/batches/{id}` | `{note}`：设置或清除批次备注（空串清除，最多 2000 字、支持多行；`V10__list_note.sql` 将列宽从 500 放宽到 2000） |
| PATCH | `/api/batches/{id}/name` | `{name}`；去空白后 1~256 字符，同一任务内重名返回 409 |
| PATCH | `/api/batches/{id}/meta` | `{name?, favorite?, pinned?, tags?, note?}`，缺省字段保持原值；批次名称同 `/name` 规则（任务内唯一、≤256）；标签去空白/去重、≤10 个且每个 ≤32 字符、不得含逗号（可为 `TAG` 集合的预定义值或自由标签），备注与行内备注同字段、同规则（≤2000 字符、统一换行） |
| DELETE | `/api/batches/{id}` | 软删批次与其用例（任务删除时这些行会被一并物理清除） |
| GET | `/api/batches/{id}/validation` | 批次字段值校验（不落库、不拦截）：`ignoreCase`（忽略大小写，默认 `false`）、`skipBlank`（不校验空值，默认 `true`）；按产品字段上绑定的校验规则逐行检查，返回 `scope=BATCH` / `ignoreCase` / `skipBlank` / `rowsChecked` / `rowsFailed` / `rowsBlocked`（存在错误级失败的用例行数）/ `failures`（每条含 `caseId` / `rowNo` / `testCaseId` / `blocked` 与失败字段 `fieldKey` / `header` / `value` / `expression` / `failedRules` / `severity`）/ `fields`（字段统计：`fieldKey` / `header` / `scope` / `ruled` / `implicit`（覆盖来自值类型引用的集合，`expression` 记为 `SET:<集合名称>`）/ `expression` / `checked` / `failed` / `blocked` / `keyField` / `blankColumn`）/ `unruledFields`（完全没有规则的字段列名）/ `truncated`（单次最多校验 2000 行）/ `enumMismatches`（**枚举一致性**：存量值已不在其值类型引用的集合里，每条含 `caseId` / `rowNo` / `testCaseId` / `fieldKey` / `header` / `value` / `setName` / `allowed`；成员被删除或改名造成的漂移，**不计入** `rowsFailed` / `rowsBlocked`，通过 / 阻断口径不变） |
| POST | `/api/batches/{id}/compare` | 批次对比（只返回结果、不落库）：`{rightBatchId, mode=FIELDS\|VALUES, align=ROW\|TESTCASE\|COLUMN, compareOrder?, leftFieldKey?, rightFieldKey?}`；`FIELDS` 只比字段清单，`VALUES` 再逐用例比字段值与公式——值比较与用例对比同一套语义（交易字段与管理列都取**原始文本**，**逐字符比较**，`1000` 与 `1,000.00` 视为不同）；`align` 决定用例对齐方式（行号 / 用例 ID / 列，默认 `ROW`；`COLUMN` 需同时给出 `leftFieldKey` 与 `rightFieldKey`，两侧可用不同字段，结果里的 `leftAlignField` / `rightAlignField` 回显所选列；`KEY` 已移除），`compareOrder=true` 时字段顺序与用例行顺序也计入差异；每侧最多比较 1000 行（超出置 `truncated`）；与自身对比、未知模式/对齐方式返回 400，批次不存在返回 404 |
| GET | `/api/batches/{id}/cases` | `q`（**搜索表达式**：纯文本只匹配产品主键列与 `$internal_data_id`，等价于 `LOWER(key_value) LIKE` / `LOWER(test_case_id) LIKE`；带字段或范围时按表达式过滤整批，写法 `[字段名]:<表达式>` / `f("字段名"):<表达式>` / `字段名:<表达式>`，范围限定词 `id:` `key:` `value:` `formula:`，运算符与字段筛选同源（`contains:` `startswith:` `endswith:` `eq:` `regex:` `empty:` `blank:` `length:` `gt:` `gte:` `lt:` `lte:` 及 `decimal:` `date:` `time:` `datetime:` `timestamp:`、符号式 `> < >= <= = !=`），空格分隔为 AND，`!` / `not:` 取反，含空格用双引号；表达式过滤在内存中对整批执行，`total` / 分页 / 排序依然准确，未知字段名返回 400）、`hasFormula`、`sort=row\|key\|formulas\|updated`（可加 `_asc` / `_desc`，缺省原始顺序升序）、`columns`（用例列表自选显示列，逗号分隔、最多 6 个、去重后按顺序返回：`sys:testCaseId` 取 `$internal_data_id`，`f:<fieldKey>` 取该字段**导入时的原始文本**；未知 token 忽略）、`withSummary`（默认 true，返回 `summary.total` / `summary.withFormula`）、`page`、`size`；每项含 `cells`（按 `columns` 顺序的 `{key, value, formula}`，未传 `columns` 时为空数组）与 `preview`（前 4 个业务字段，供旧页面使用）；另返回 `duplicates.{business,core}`（本批次内重复的 Business / Core Business Record Id，仅提示不拦截） |
| POST | `/api/batches/{id}/cases/bulk-update` | 批量改写批次内某个字段：`{fieldKey, mode=VALUE\|FORMULA\|CLEAR, value?, formula?, valueSet?, valueItem?, query?, hasFormula?, caseIds?, scope?, dryRun?}`。`caseIds` 非空时只更新这些用例，否则按 `query`（与用例列表**同一套搜索表达式**，纯文本仍是主键 + `$internal_data_id`）/`hasFormula` 过滤整批；**两者都没有时必须显式声明 `scope=BATCH`**（默认值不存在，避免字段名写错时静默改写整批，缺失返回 400）；`scope` 可取值 `BATCH` / `FILTER` / `SELECTION`，须与负载一致；`valueSet` + `valueItem` 表示新值/公式取自【元数据】集合（集合的内容类型须与模式一致，值集合取枚举值的**名称**，公式集合取其 `content`）；`dryRun=true` 只返回 `matched` 与前后对照样例。写入时提交的 `value` 文本成为该字段**新的原始文本**（保留空格/千分位等写法），并同步刷新归一化副本，`CLEAR` 时两者一并删除。唯一键字段批量设同值返回 409，单次上限 `app.limits.max-bulk-field-update`（默认 5000）超限返回 413 |
| GET | `/api/cases/{id}` | 用例详情：`data` 是归一化副本（**仅**日期 / 时间 / 日期时间 / 布尔 / 数值类型，供排序、搜索、筛选），`values` 是全部交易字段的**原始文本**（展示用），`managed` 为管理列原文；另含 `formulas` / `extras` / `version` / `originalRecordId` / `businessRecordId`（含管理列原文）/ `coreBusinessRecordId`（仅交易字段原文）。业务处理一律使用原始文本（存于 `raw_json`） |
| GET | `/api/cases/{id}/vertical` | 纵向视图（`caseId` / `testCaseId` / `productId` / `productName` / `rowNo` / `rowCount` + `sections`：`trade` / `managed` / `extras` 分组；每行 `{fieldKey, header, value, normalized, formula, type, key, blankColumn}`，`value` 是原始文本，`normalized` 是该字段的归一化副本（ISO 文本；`TEXT` / 枚举与未映射列无副本为 `null`），界面「值」筛选按类型比较时用它，因此 `dd.MM.yyyy`、中文日期、`HHmm` 等写法也能用 `date:` / `time:` / `datetime:`；标识类信息（用例代号、三个 Record Id、源行号）不再作为分组返回，仍可在用例详情接口与列表列中查看） |
| PATCH | `/api/cases/{id}` | `{version, values, managed, formulas}`，版本不匹配返回 409；`values` / `managed` 中的字符串同时成为该字段**新的原始文本**（保留前后空格、千分位与原始日期写法），并同步刷新归一化副本（仅日期 / 时间 / 日期时间 / 布尔 / 数值）；`formulas` 为字段到公式的映射：非空值覆盖该字段公式（须以 `=` 开头），空串删除公式（静态值保留）；管理列与唯一键字段不接受公式（400 / 409）；保存后按原文重算 `businessRecordId`（改管理列也会变）与 `coreBusinessRecordId`（仅交易字段变化才变） |
| GET | `/api/cases/search` | 全租户用例搜索，供「用例对比」挑选对手用例：`q`（自由文本匹配**字段值**与 `$internal_data_id`（`test_case_id` 列），不区分大小写；不再为「唯一键字段」（原 Trade ID）单独开一条匹配通道，它的取值按普通字段值参与匹配；若为 **用例 ID**（UUID）则精确定位该条，若为 **批次 ID** 则列出该批次用例，若为 **任务 ID** 则列出该任务下各批次用例）、`page`、`size`；返回 `match`（`TEXT` / `CASE` / `BATCH` / `TASK` / `NONE`）、`items`（每条含 `id` / `testCaseId` / `keyValue` / `rowNo` / `productId` / `productName` / `batchId` / `batchName` / `taskId` / `taskName`）、`total`、`totalPages` |
| POST | `/api/cases/{id}/compare` | 用例对比（只返回结果、不落库）：`{rightCaseId}`；结果为两例的并集字段清单，每项含 `fieldKey` / `header` / `scope`（`TRADE` / `MANAGED`）/ 左右取值 / 左右公式 / `status`（`SAME` / `DIFFERENT` / `LEFT_ONLY` / `RIGHT_ONLY`，与自身对比 400、用例不存在 404）；取值**按存储文本逐字符比较**（`1000` 与 `1000.00` 视为不同），公式也按原文比较 |
| DELETE | `/api/cases/{id}` | **硬删**（不可恢复）：删除该用例行，并清除 `cloned_from` 与 `external_job_case` 中对它的引用 |
| GET | `/api/cases/{id}/validation` | 单用例字段值校验（不落库、不拦截）：`ignoreCase`、`skipBlank` 与批次端点同义，返回结构相同（含 `enumMismatches`），`scope=CASE` |
| POST | `/api/cases/bulk-delete` | `{ids:[...]}`，≤ 500 |
| GET | `/api/search` | 全局搜索：`q`（自由文本 + 限定词，≥2 字符）、`limit`（每组上限，默认 20，≤50）；限定词 `tag:` `product:` `batch:` `case:` `value:`（别名 `field:`）`note:` `file:` `batchid:` `scope:batch\|case`；用例组的自由文本匹配字段值与 `$internal_data_id`（`test_case_id`），不再为唯一键字段单独开一条匹配通道；返回 `batches` / `cases` 两组命中及 `truncated`，批次级限定词同时收窄用例组 |

## 克隆

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/clones/preview` | `{caseIds, copies, template, note}` → 计划行与冲突 |
| POST | `/api/clones` | 执行，返回 `{batchId, created}`；克隆批次继承原批次的 `taskId`（同时记 `parentBatchId`），因此与原批次一起出现在任务的批次列表中，任务的 `batchCount` 相应 +1 |

模板 token：`{base}` `{seq}` / `{seq:02}` `{uuid}` `{date:yyyyMMdd}` `{batch}`。

## 导出

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/exports/precheck` | 返回 `valid`、`rowCount`、`headers`、`sampleRow`、`issues`；`sampleRow` 已应用 `overrides` 并重算公式；`options.includeHeader=false` 时 `headers` 仍是列名（预览用），只是写出的 CSV 不含表头行 |
| POST | `/api/exports` | 生成 CSV 并**存档为记录**（返回 `exportId`、`fileName`、`rowCount`、`size`、`warnings`、`overrides`、`formulaErrorCount`），前端不再自动下载 |
| PATCH | `/api/exports/{id}/name` | `{name}`：改导出记录的名称（trim 后 ≤256 字；**空串 / 空白表示恢复默认**，即存回 `file_name`），返回 `{id, name}`；过长返回 400，记录不存在返回 404 |
| PATCH | `/api/exports/{id}/note` | `{note}`：设置或清除导出记录备注（空串或 `null` 清除），最多 2000 字、支持多行；返回 `{id, note}` |
| GET | `/api/exports` | 导出记录：`q`（**限定词搜索**：`name:`（记录名称）/ `file:` / `product:` / `note:` / `tag:` / `id:` / `batch:`，`!` / `not:` 取反、含空格值用双引号、多个条件 AND、裸词搜全部字段，均为大小写不敏感的子串匹配；SQL 侧拼装（`ac.core.persistence.ExportQuery`），分页仍在数据库）、`product`（产品名称或产品 `id`）、`batchId`、`tags`（逗号分隔，`tag` 亦接受为单值别名）、`tagMode=ANY\|ALL`（默认 `ANY`）、`from` / `to`、`sort=created\|rows\|size`（可加 `_asc` / `_desc`）、`page`、`size`；返回项含 `name`（记录名称，默认等于 `fileName`）、`options`（含 `overrides`、`formulaErrors` 与 `recalcWorkbook` 明细）、`tags`（字符串数组）、`baseProductName` / `productGroupName`（产品所属基产品与产品组，缺失时不返回）、`fileExists`、`downloadUrl`，以及 `recalcWorkbook`（`{fileName, size, exists, downloadUrl}`，该次导出未做公式重算时为 `null`）与 `recalcFormulas`（`{fileName, size, exists}`：导出时一并留存的**公式清单**，同目录 `<同名>.formulas.tsv`，行格式 `行号 TAB 列名 TAB 公式`，该次导出未做公式重算时为 `null`） |
| GET | `/api/exports/tags` | 标签计数（面板的标签下拉）：`q` / `product` 与列表同义，标签维度不参与过滤；返回 `{items: [{value, count}]}`，按计数降序、同数按名称升序 |
| PATCH | `/api/exports/{id}/tags` | `{tags: [...]}`：替换导出记录的标签，空数组清除。服务端 trim、忽略空项、去重（不区分大小写）、单个标签不含逗号且 ≤32 字、最多 10 个（超限或非法返回 400），记录不存在返回 404；返回 `{id, tags}` |
| GET | `/api/exports/{id}` | 单条导出记录（与列表项同构：`options`、`fileExists`、`downloadUrl`、`recalcWorkbook`、`recalcFormulas`），供导出浏览控制台 `/exports/browse` 使用；不存在返回 404 |
| GET | `/api/exports/{id}/rows` | **导出记录的行窗口（导出浏览控制台的侧栏与行搜索）**：`q`（与批次用例列表同一套表达式语言，如 `[Notional]:decimal:>1000`、`f("Notional"):date:2026-11`、`key:` / `id:` / `value:` / `value:empty:`、`!` / `not:` 取反、引号包值；**裸词只匹配产品主键列，文件没有主键列时裸词不匹配任何行**，其它列请用 `[列名]:` / `value:`）、`from`（0 基起始下标，按匹配结果计）、`size`（默认 50，上限 200）、`sort=row\|key_asc\|key_desc`（默认 `row` 文件顺序；按产品主键排序时先收集命中行的主键排序、再第二趟只读窗口内的行，内存只与命中数相关）、`filter=all\|formula\|error`（默认 `all`；`formula` 只保留带重算公式的行，行号取自 `recalcFormulas` side 文件，`error` 只保留有重算失败单元格的行，行号取自 `options_json.formulaErrors[].exportRow`，未知取值按 `all` 处理；`matched` 反映筛选后的行数，`total` 仍是文件行数）；返回 `headers`（文件表头；导出未写表头时合成 `$col1..$colN`）、`rows[].rowNo`（**文件内绝对 1 基数据行号**，可直接喂给 `/validation?row=`）、`rows[].cells`、`rows[].formulas`（该行公式单元格的公式，键为**小写列名**，没有公式的行为空对象；读自 `options_json.recalcFormulas` 指向的 side 文件，文件缺失时整列为空且不影响浏览）、`from`、`size`、`total`（文件数据行数，取记录里的 `rowCount`）、`matched`（命中行数，空表达式时等于 `total`）；按存档文件的 `delimiter` 与 `lineEnding` 解析（记在 `options_json`，旧记录缺失时按自动识别），文件带不带表头由 `options_json.includeHeader` 判定（旧记录按 `rowCount` 与文件记录数比较推断）；列名可用表头、字段 key、显示名与别名（产品定义提供）；`q` 里的未知列返回 `400`（`Unknown column in the search`），文件缺失返回 404 |
| GET | `/api/exports/{id}/preview` | 导出数据预览：`?limit=`（默认 100，上限 500），返回 `fileName` / `rowCount` / `shownRows` / `truncated` / `headers` / `rows`；按存档文件自身的分隔符、换行符与是否带表头（`options` 里的 `delimiter` / `lineEnding` / `includeHeader`；旧记录按自动识别与 `rowCount` 推断）解析，**无表头记录的 `headers` 合成为 `$col1..$colN`、第一行即数据**，行数超限时截断而非报错；文件缺失返回 404 |
| GET | `/api/exports/{id}/validation` | 导出记录的字段值校验（只读、不落库）：`row`（1 基数据行，省略则校验整份导出，最多 2000 行并在 `truncated` 标注）、`ignoreCase`（默认 `false`）、`skipBlank`（默认 `true`）；行从存档 CSV 读回，列按表头与产品字段匹配（`Case Id` 等管理列按列名（存储键）识别，产品未声明的列忽略）；`scope` 为 `EXPORT`，`failures[].rowNo` 是 CSV 数据行号，`formulaCells` 是因导出写的是公式计算结果而跳过的单元格数（规则为存量值而写）；未知记录或行号返回 404 |
| GET | `/api/exports/{id}/download` | 下载存档的 CSV（`Content-Disposition` 带 UTF-8 文件名） |
| GET | `/api/exports/{id}/recalc-workbook` | 下载**公式重算保留的工作簿**（`application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`）：仅当该次导出开启了公式重算时存在（`options.recalcWorkbook` 非空），内容是「批次基线工作簿 + 写回后的用例取值 + 原始公式」，重算失败的单元格带批注（错误码 + 原因）；记录没保留工作簿或文件已不在时返回 `404` |
| POST | `/api/exports/{id}/compare` | 导出记录对比（只返回结果、不落库）：`{rightExportId \| rightBatchId, mode=FIELDS\|VALUES, align=ROW\|COLUMN, compareOrder?, leftFieldKey?, rightFieldKey?}`（两个 right* 二选一，一个对象是另一条导出记录或已导入批次）；`FIELDS` 只比列名，`VALUES` 再逐行比单元格文本（导出侧取 CSV 文本、批次侧取用例原始文本，均逐字符比较）；`align=COLUMN` 需同时给出 `leftFieldKey` 与 `rightFieldKey`（列 key = 规范化列名 + `#` + 出现次序），结果回显 `leftAlignField` / `rightAlignField` 与两侧 `kind`（`EXPORT` / `BATCH`）；每侧最多比较 500 行（超出置 `truncated`）；自身对比、两个 right* 同时给出、未知模式/对齐方式/列返回 400，记录或批次不存在返回 404 |
| DELETE | `/api/exports/{id}` | 删除导出记录，并删除存档的 CSV、重算工作簿与公式清单（批次、用例与上传文件属于导入，不受影响）。导出浏览面板的垃圾桶按钮就调用它 |

请求体：

```json
{
  "batchId": "可选，与 caseIds 二选一",
  "caseIds": ["可选"],
  "options": {
    "delimiter": ";",
    "quoteAll": false,
    "includeHeader": true,
    "lineEnding": "\r\n",
    "bom": false,
    "managedColumns": "CUSTOM",
    "formulaAsValue": true,
    "blankHeaders": true
  },
  "recalculateFormulas": true,
  "forceFormulaErrors": false,
  "overrides": [
    { "fieldKey": "notional", "mode": "VALUE", "value": "3000000" },
    { "fieldKey": "fixedRate", "mode": "FORMULA", "formula": "=D2/500000" },
    { "fieldKey": "direction", "mode": "CLEAR" },
    { "fieldKey": "notionalCurrency", "mode": "VALUE", "valueSet": "CURRENCY_X", "valueItem": "USD" }
  ]
}
```

`options` 中**每个字段都可省略**（省略即沿用该租户在「设置」中保存的默认值，`options` 整体省略同理），
因此只传需要的差异项即可，例如 `"options": {"lineEnding": "LF"}`。`lineEnding` 仅接受 `"\n"` / `"LF"` 与
`"\r\n"` / `"CRLF"`，`managedColumns` 接受 `ALL`（默认）/ `MANAGED` / `BUSINESS` / `CUSTOM`（旧值 `NONE` / `KNOWN` 按 `BUSINESS` 解析），`CUSTOM` 必须同时给出 `columns`（字段 key 的有序列表，空列表或未知字段返回 400），其他值返回 400，避免写出破坏结构的
文件；`delimiter` 支持 `","`、`";"`、`"TAB"` / `"\t"`、`"|"` 或单个字符。
`blankHeaders`（默认 `true`）决定**空列列名还原**：导出时按产品定义里 `blankColumn` 的字段识别出空列并**记忆**在该记录的
`options.blankColumnHeaders`（导出的列名列表）里；`GET /api/exports/{id}/download` 在返回 CSV 前把表头记录中这些列名改写为空
（保留 BOM、引号风格、分隔符与行结束符，数据行逐字节透传），重算工作簿的表头单元格同样置空；存档文件本身仍保留 `$colN`，
导出浏览、预览与对比照旧显示并列在导出记录的选项摘要里（`空列还空 N 列`）。传 `false` 时不记忆也不还原（摘要显示`空列保留列名`）。

`overrides` 为**导出前的临时更新（不写库）**：规则与批量更新一致（值按字段类型解析、公式须以 `=` 开头、
集合的内容类型须与方式匹配、必填字段不可清空、只读标识列不可改），区别是只作用于本次导出的 CSV 与预检样例，
用例本身保持原值；公式类临时更新会参与导出前的公式重算，其他列引用该字段时同样看到新值。多行导出时若把
唯一键字段（`uniqueField`）改成同一个值，或给唯一键设置公式，直接返回 409。导出完成后各条临时更新会写入
导出记录的 `options.overrides`（`fieldKey` / `header` / `mode` / `display` / `keyField` / `blankColumn`），导出结果与「导出记录」据此
标记与提醒；CSV 文件本身不写入任何标记，可原样回导。

`recalculateFormulas` 缺省为 `true`：导出前用批次的不可变基线工作簿重算公式，公式字段输出重算后的值
（当前用例值先按 Excel 原生类型写回对应单元格，未导入的行与辅助列沿用基线原值）。**求值失败默认拒绝导出**：
`POST /api/exports` 返回 `400`，`details.issues[].code = FORMULA_RECALC_FAILED`（问题项带 `row` / `column` / `header` / `fieldKey`，界面按行分组），消息包含列号、行号、字段列名与
Excel 错误码或 POI 的不支持原因；预检接口同样把这些记为 ERROR（`valid=false`）并给出 `sampleRow`（重算后的值）。
跨多个批次或基线缺失导致未重算时只给 `FORMULA_RECALC_SKIPPED` 警告，导出照常。传 `recalculateFormulas=false`
可跳过重算、直接输出用例存储值。

`forceFormulaErrors`（默认 `false`，**仅在 `recalculateFormulas` 为 `true` 时生效**）：为 `true` 时求值失败不再
拒绝导出，失败单元格写入错误文本——能取到 Excel 错误码就写错误码本身（`#DIV/0!`、`#VALUE!`、`#N/A` 等），
取不到时写 `!ERR`；此时预检把 `FORMULA_RECALC_FAILED` 降级为 WARN（`valid` 仍为 `true`，`sampleRow` 里就是错误文本）。
导出结果额外返回 `formulaErrorCount`；失败单元格以 `{caseId, fieldKey, header, column, row, formula, exportRow, error}` 记入导出记录的
`options.formulaErrors`（最多 200 条，`options.formulaErrorCount` 为全量条数，同时 `options.forceFormulaErrors=true`），
「导出记录」据此展示「公式重算错误」列与详情抽屉的明细。`formula` 是失败单元格当时携带的**公式原文**（带前导 `=`，读不出来时为空串），
`column` / `row` 是**源工作簿**里的列行号，`exportRow` 是该用例在**导出的 CSV** 里的一基数据行号，
因此导出记录的「纵向查看」能按当前行把带公式重算错误的字段标出来（`exportRow` 缺失的老记录不标记）。

## 产出

外部「批量导入工具」派发链路已移除（`/api/external-jobs/*` 不再提供），产出浏览端点保留用于查看历史产出：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/outputs` | 产出浏览（可 `jobId` 过滤） |
| GET | `/api/outputs/{id}` | 产出详情 |
| GET | `/api/outputs/{id}/cases` | 产出内用例 |
| DELETE | `/api/outputs/{id}` | 删除产出及其批次 |

## 其他

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/resources/stats` | 当前租户的资源统计：文件区域（文件数 / 占用 / 最近变更）、数据库产品与版本、各业务表行数、运行时（堆/非堆、线程、运行时长、处理器、系统负载）与磁盘空间 |
| GET | `/api/audit` | 审计记录：`module`（`PRODUCT_DEFINITION` / `META_DICTIONARY`，历史记录还可能是 `TASK` / `BATCH` / `CASE` / `EXPORT` / `OUTPUT` / `EXTERNAL_JOB` / `OTHER`）、`entityType`、`action`、`q`、`from`、`to`、`page`、`size`；`app.audit.enabled=false` 时返回 404 |
| GET | `/api/audit/facets` | 审计面板的维度计数：`modules` / `entities` / `actions` / `total`，每个维度忽略自身筛选；关闭审计时返回 404 |
| GET | `/api/settings` | 租户导出默认值 |
| PUT | `/api/settings` | 保存导出默认值；**逐字段合并**：只提交需要修改的键，未提交的键沿用已保存的值（`lineEnding` 只接受 LF/CRLF，`managedColumns` 只接受 ALL/MANAGED/BUSINESS/CUSTOM（旧值 NONE/KNOWN 按 BUSINESS 解析），`columns` 为字段 key 数组，其他值 400） |
| GET | `/api/settings/ui` | 界面偏好：`{issueInlineLimit}`——导入问题清单就地展开的条数上限（租户级，来自 `app.ui.issue-inline-limit` 或已保存的租户值） |
| PUT | `/api/settings/ui` | `{issueInlineLimit}`：保存界面偏好；值会被**夹到 5–200** 而不是报错，省略该键则保持原值 |
| GET | `/api/i18n` | 当前语言的文案字典 `{locale, messages}` |
| GET | `/actuator/health` | 健康检查 |

## 多语言

支持三种语言：`zh-CN`（简体中文，默认）、`zh-HK`（简体中文（香港））、`en`（英语）。

- 语言保存在 `lang` Cookie（一年有效），可用 `?lang=en` 临时切换；
- 服务端用 `messages*.properties` 渲染页面标题与静态文案，前端用 `/api/i18n` 取同一套字典；
- 顶栏语言下拉切换后会重新加载页面；
- 目前覆盖全站外壳（顶栏、导航、通用状态徽标）与「产品定义」「元数据」两个页面，其余页面保留中文，可按同一套 key 逐步迁移。


## 数据归档

归档是独立的文件夹（`data/archives/{tenant}/{archiveId}`），不随 `--init-database` 删除；一次只允许一个归档 / 加载操作，操作期间其他请求返回 `503`（`Retry-After: 5`）。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/archives` | 归档列表（读 `manifest.json`）：`q` 匹配名称 / 说明 / ID，`sort` = `createdAt`（默认）/ `name` / `size`，`dir` = `desc`（默认）/ `asc`；每项含 `keepMetadata` / `keepDefinition`（旧 manifest 无此两字段时为 `null`，表示归档后已复位） |
| GET | `/api/archives/state` | 当前租户状态：`clean`、`counts`（业务与定义表行数）、`fileCount` / `fileBytes`、`appVersion` / `schemaVersion` / `dataVersion` |
| GET | `/api/archives/{id}` | 归档详情：`{manifest, path}`，`path` 为归档文件夹的绝对路径（读取时解析，跟随当前数据目录），不存在返回 404 |
| GET | `/api/archives/loaded` | 当前数据来自哪个归档：`{manifest, path}`；未加载归档时两者均为 `null`。同一进程内一旦加载过就一直返回该归档（表示「当前数据基于该归档」），进程重启后仅当数据自加载以来没有变化（行数 / 最新更新时间 / 租户文件的指纹一致）才继续返回，否则清空标记 |
| GET | `/api/archives/{id}/precheck` | 加载前检查：`allowed` 与 `checks[]`（`code` / `level` = `OK`/`WARN`/`BLOCK` / `message`），含数据版本、结构版本、应用版本、清洁状态与定义状态（`DEFINITION_STATE`：当前元数据 / 产品定义与出厂基线不同时给 `WARN`，加载会覆盖，不阻塞） |
| POST | `/api/archives` | `{name, description, keepMetadata?, keepDefinition?}`：导出数据库（`SCRIPT` + gzip）、移出 `uploads/batches/exports/jobs`、写 manifest，然后 `DROP ALL OBJECTS` + Flyway 重建 + 必需元数据（`keepMetadata` 时改为回写归档前的元数据集合与取值，`keepDefinition` 时连同基产品 / 字段 / 产品 / 字段一起回写，且隐含 `keepMetadata`），返回新归档；名称必填 ≤120 字符，说明 ≤4000 字符（可多行） |
| POST | `/api/archives/{id}/load` | 加载归档：重新校验后 `DROP ALL OBJECTS` → `RUNSCRIPT` 回灌 → Flyway 升级到当前版本 → 补齐必需元数据 → 文件区移回；不满足条件返回 `409 INVALID_STATE`（`details.checks` 列出原因） |
| DELETE | `/api/archives/{id}` | 永久删除归档文件夹；当前加载的归档受保护，返回 `409 CONFLICT` |

## 页面

| 路径 | 页面 |
| --- | --- |
| `/` | 任务管理 |
| `/import` | 导入向导 |
| `/tasks/{id}` | 任务详情 |
| `/batches` | 批次列表（导入 + 克隆） |
| `/batches/{id}` | 批次详情 |
| `/outputs`、`/outputs/{id}` | 产出浏览 / 详情 |
| `/products` | 产品定义（产品组 → 基产品 → 产品） |
| `/meta` | 元数据 |
| `/resources` | 资源统计 |
| `/audit` | 审计日志（`app.audit.enabled=false` 时 404） |
| `/about` | 关于 |
