# 演示数据

由 `gradle :otc-clear-web:generateSamples`（前四个文件）与
`gradle :otc-clear-web:generatePositiveSamples`（`all_positive.xlsx` 与 `positive_medium.csv`）、
`gradle :otc-clear-web:generateNegativeSamples`（`negative*` 三个文件）生成，
源码分别是 `otc-clear-web/src/test/java/ac/tools/SampleWorkbookGenerator.java`、
`PositiveSampleGenerator.java` 与 `NegativeSampleGenerator.java`。生成结果由 `ac.web.SampleDataTest` 与
`ac.tools.PositiveSampleTest`（尺寸 / 类型格式覆盖 / 四种空值形态 / 公式种类 / 超长与多行文本 /
每个非空格子都能解析）、`ac.tools.PositiveSampleRecalculationTest`（按导出时的重算路径重新计算公式，
零失败）、`ac.tools.PositiveSampleImportTest`（真实 HTTP 导入：空值列建为非必填后预览零问题、导入
`SUCCEEDED`、行数一致），以及 `ac.tools.NegativeSampleTest` / `ac.tools.NegativeSampleQuickFieldTest`
（负向样例的行列数、空列名位置、无公式，以及快速字段对它们的解读）校验，改动会直接导致测试失败。

| 文件 | 产品 | 结构 | 用途 |
| --- | --- | --- | --- |
| `irs_workbook.xlsx` | IRS / OIS | 5 个 sheet | 多 sheet 解析、表头行偏移、公式列、宽表、含 `Report Timestamp` 的完整定义 |
| `irs_cases.csv` | IRS | 28 列 × 3 行 | 含 `Case Id` / `Remark` 管理列与必填业务列 `Report Timestamp`，覆盖 IRS 全部 25 个业务列，另加一个未映射列 `Extra Ref` |
| `ois_cases.csv` | OIS | 20 列 × 2 行 | 无管理列，覆盖 OIS 全部 20 个业务列 |
| `ccsirs_wide.csv` | CCSIRS | 70 列 × 100 行 | 宽表 CSV，左侧 4 个管理列 + 66 个交易列（覆盖 CCSIRS 全字段） |
| `all_positive.xlsx` | 通用（按列名建产品） | 4 个 sheet | 七种类型多格式覆盖 + 四种空值形态（散布与成块）+ 19 种公式 + 超长/多行文本 + 五套不同的主键列名；文件名是历史遗留，内容已不再是纯 positive |
| `positive_medium.csv` | 通用（按列名建产品） | 50 列 × 60 行 | 中等规模、无公式、**无空值**、主键列仍叫 `Trade Id`，是唯一仍「全 positive」的样例 |
| `negative_empty_cols.csv` | 通用（快速字段） | 8 列 × 30 行数据 | 列名行有 4 个空列名（首列、第 4 / 6 列、末列），每列都有值：演示「忽略空列」开关 |
| `negative_no_headers.csv` | 通用（快速字段） | 5 列 × 66 行，无列名行 | 没有列名行：演示「包含 Headers」关掉后按 `$colN` 编号 |
| `negative.xlsx` | 通用（快速字段） | 2 个 sheet：`empty_cols`（8 列 × 12 行数据）、`no_headers`（5 列 × 45 行） | 同一套形状放进工作簿，用于验证工作簿与分隔符文件在空列规则上的差别；不含任何公式 |

## all_positive.xlsx 的 4 个 sheet

| # | Sheet | 结构 | 首列（主键） | 说明 |
| --- | --- | --- | --- | --- |
| 1 | `少量` | 30 列 × 8 行 | `Trade Id` | 固定的 27 列类型块（含 3 个公式列） |
| 2 | `中等` | **48 列 × 60 行** | `Trade Id` | 类型块 + 6 个公式列 + 15 个填充列 |
| 3 | `大量` | **120 列 × 150 行** | `Position Id` | 类型块 + 19 个公式列 + 74 个填充列 |
| 4 | `多产品` | 4 个区块 | 每块不同 | 每个区块是另一套产品样例，表头行 / 起始列各不相同，无空值 |

- 表头都在第 1 行（`多产品` 除外），数据从第 2 行开始，列名与字段一一对应，因此用「快速字段」或
  「按列名建字段」即可生成匹配的产品；把含空值的列设为**非必填**后导入为零问题。
- **主键列名逐 sheet 不同**：只用 `Trade Id`、`Position Id` 两种，`多产品` 的四个区块更是一块一个名字
  （`Order Id` / `Swap Id` / `Deal Id` / `Contract Id`），用来验证「不同产品的主键字段名可以不一样」；
  取值形状仍统一为 `IRS-2026-xxxx`（列名与取值格式解耦），`positive_medium.csv` 的首列仍是 `Trade Id`。

### 空值：四种形态、两种分布

| 形态 | 写入方式 | 导入看到的结果 |
| --- | --- | --- |
| 真空单元格 | 该格完全不写 | 空值 |
| 空串 | 写入空字符串 | 空值 |
| 仅空格 | 写入三个空格 | 去空格后为空值 |
| 整列缺失 | 有表头，下方一格都没有 | 整列空值 |

- **成块空缺**：每个 sheet 三块，分别是真空单元格、空串、仅空格（Excel 行号：`少量` 6-7 / 3-4 / 8-9；
  `中等` 14-19 / 32-34 / 47-49；`大量` 42-51 / 92-97 / 122-127）。
- **稀疏散布**：按固定取模规则（约百分之三的格子）散落在整表范围，**主键列（首列）永不空缺**
  （查找类公式拿它当键）；散布的空值三种形态轮流出现。
- **整列缺失**：`中等` 最后 2 列、`大量` 最后 5 列（都是填充列），表头齐全、数据全空。
- **公式跟着空**：单元格引用类、拼接类、查找类、日期函数类的公式，只要它读的源列在当行为空，
  该公式格也留空（`=A2` 复制空值、`=YEAR()` 遇到空日期都会出错），因此不会出现 `#VALUE!`。
- 这三张 sheet 之外，`多产品` 与 `positive_medium.csv` 不含空值。

### 类型块（前 27 列，每个 sheet 都有）

首列是主键（`少量`/`中等` 为 `Trade Id`、`大量` 为 `Position Id`），其余为
`Counterparty` / `Currency` / `Remark`（TEXT）、`Quantity`（INTEGER，原生数值）、
`Quantity Signed`（`-2500` / `+2501`）、`Notional`（`1,250,000`）、
`Notional Decimal`（DECIMAL，原生数值）、`Rate`（`-0.0325`）、`Amount`（`1,234,567.00`）、
`Fee Amount`（DECIMAL）、
`Trade Date`（`2026-01-15`，**真实日期单元格** + `yyyy-mm-dd` 显示格式，`YEAR` / `EOMONTH` 公式的数据源）/
`Settlement Date`（`01/27/2026`）/
`Booking Date`（`20260115`）/ `Value Date`（`2026/1/15`）/ `Fixing Date`（`2026.1.15`）/
`Notice Date`（`27 Jan 2026`）（DATE）、`Cut Off Time`（`09:30:15`）/ `Fixing Time`（`09:30:15.100`）/
`Window Start`（`9:30`）/ `Window End`（`9:30 AM`）（TIME）、
`Timestamp`（`2026-01-15 09:30:15`）/ `Iso Timestamp`（`2026-01-15T09:30:15`）/
`Precise Timestamp`（`…15.100`）/ `Local Timestamp`（`15/1/2026 9:30`）（DATETIME）、
`Is Cleared`（`TRUE`）/ `Is Novated`（`1`）（BOOLEAN）。

### 填充列与公式列

- **填充列**：`Text 01…` / `Count 01…` / `Price 01…` / `Date 01…` / `Time 01…` / `Timestamp 01…` /
  `Flag 01…`，七类型循环、每轮换一种写法，因此宽表范围内的格式覆盖更全：
  `１２００`（全角整数）、`1.8E3`（科学计数）、`yes` / `no`、`Y` / `N`、`true` / `false` 等。
- **公式列**（`多产品` 除外，`大量` 载 19 种、`中等` 载前 6 种、`少量` 载前 3 种）：

| # | 列名 | 公式 | 读回类型 |
| --- | --- | --- | --- |
| 1 | `Notional Copy` | `=H2` 单元格引用 | DECIMAL |
| 2 | `Quantity Doubled` | `=E2*2` | INTEGER |
| 3 | `Total Fees` | `=SUM(H2,K2)` | DECIMAL |
| 4 | `Rounded Fee` | `=ROUND(H2*1.05,2)` | DECIMAL |
| 5 | `Quantity Band` | `=IF(E2>1000,"HIGH","LOW")` | TEXT |
| 6 | `Trade Reference` | `=A2&"-"&B2` | TEXT |
| 7 | `Key Value Upper` | `=UPPER(A2)` | TEXT |
| 8 | `Key Value Length` | `=LEN(A2)` | INTEGER |
| 9 | `Balanced` | `=AND(E2>0,H2>0)` | BOOLEAN |
| 10 | `Report Date` | `=TODAY()`（`yyyy-mm-dd` 格式） | DATE |
| 11 | `Remark Lookup` | `=VLOOKUP(A2,$A$2:$D$151,4,FALSE)` | TEXT |
| 12 | `Notional By Trade` | `=INDEX($H$2:$H$151,MATCH(A2,$A$2:$A$151,0))` | DECIMAL |
| 13 | `Trade Label` | `=CONCATENATE(A2," / ",B2)` | TEXT |
| 14 | `Notional Text` | `=TEXT(H2,"#,##0.00")` | TEXT |
| 15 | `Trade Year` | `=YEAR(L2)` | INTEGER |
| 16 | `Month End` | `=EOMONTH(L2,0)`（`yyyy-mm-dd` 格式） | DATE |
| 17 | `Quantity Grade` | `=IF(E2>1500,IF(H2>1234567,"HIGH NOTIONAL","LOW NOTIONAL"),"SMALL")` | TEXT |
| 18 | `Small Sheet Quantity` | `='少量'!E2` 跨 sheet 引用 | INTEGER |
| 19 | `Rows With Quantity` | `=COUNTIF($H$2:$H$151,">0")` | INTEGER |

公式结果都能按所在列的类型解析（`TODAY` / `EOMONTH` 带日期样式，因此读回 ISO 日期），因此导入不受影响。

**公式在导出重算时同样成立**：导出会把导入值按字段类型写回基线（`Trade Date` 因此变成真实日期），
再逐格重算，所以 `YEAR` / `EOMONTH` 直接取 `Trade Date`，不再套 `DATEVALUE`（对真实日期会得到
`#VALUE!`）。这条路径由 `PositiveSampleRecalculationTest` 守着：三张 sheet 的重算失败数必须为 0，
因此样例不会出现「导入正常、导出重算报错」的情况。

### 超长文本与多行文本

`Remark` 列（三张 sheet 与 `positive_medium.csv` 都有）按行号取模放入两种形态，用来演示表格里的
省略号与展开：

| 行（数据行 0 起） | 内容 | 形态 |
| --- | --- | --- |
| `rowIndex % 9 == 1` | 约 110 个字符，中文 + 英文，含逗号与双引号 | 单行超长文本 |
| `rowIndex % 9 == 5` | 三行（`第一行…` / `第二批…` / `联系人…`） | 多行文本（值内带 `\n`） |
| 其余 | `含逗号,N 与"引号"的备注` | 普通带引号文本 |

- `positive_medium.csv` 里这两类取值按 RFC 4180 加引号，多行文本的换行在引号内，导入仍按 60 行读入。
- `Remark Lookup`（VLOOKUP）取的就是这一列，所以超长／多行文本也会出现在公式结果列里。

### 多产品 sheet 的 4 个区块

| 区块 | 产品样例 | 表头行 | 起始列 | 数据行 |
| --- | --- | --- | --- | --- |
| 1 | IRS（Order Id / Trade Date / Notional / Fixed Rate / Direction / Is Cleared） | 1 | A | 5 |
| 2 | OIS（Swap Id / Start Date / Maturity Date / Fixed Rate / Day Count / Compounding） | 9 | B | 4 |
| 3 | FX Forward（Deal Id / Value Date / Currency Pair / Amount / Rate / Settled） | 17 | A | 5 |
| 4 | CCSIRS 风格（Contract Id 起 10 列，含 Timestamp 与 Is Novated） | 25 | C | 6 |

四个区块的主键列名互不相同（`Order Id` / `Swap Id` / `Deal Id` / `Contract Id`），
因此分别建四个产品也不会撞字段名。
区块 3 的表头上方有一行标题，区块之间空两行，因此可以演示「列名行号」「定义起始列」「结束列」三个设置：
选哪个区块就调对应的三个值，其余区块的数据不会被读进来。

## positive_medium.csv

50 列 × 60 行，列结构与 `中等` sheet 的前 50 列相同（类型块 + 23 个填充列，无公式列），
**不含空值**，因此列全部可以建成必填字段。
含逗号、引号与换行的取值按 RFC 4180 加引号（`"含逗号,1 与""引号""的备注"`、`"1,250,000"`，
以及 `Remark` 列里的超长文本与三行文本），可以直接用 CSV 阅读器或本系统的导入向导读取，
带换行的取值仍算同一行记录（文件物理行数因此多于 60 行）。

## 负向样例（空列名 / 无列名行）

三个文件都由 `NegativeSampleGenerator` 生成，`gradle :otc-clear-web:generateNegativeSamples` 可重新生成。
它们专门用来验证快速字段（快速导入）的两个读取选项：**忽略空列**与**包含 Headers**，所以全部是「列名为空」
或「根本没有列名行」的形状，**不含任何公式**、没有合并单元格。其中 `negative_empty_cols.csv` 与
`negative.xlsx` 的 `empty_cols` 也可以拿去走**导入向导**的「忽略空列」：先按这两个文件用快速字段建产品和字段
（产品会被强制为严格模式），再到导入向导里选它——勾选「忽略空列」时空列整列斜纹并报 `STRICT_ORDER_MISMATCH`，
取消勾选后起始列自动识别为 1、8 列按位置全部匹配并可提交。

### negative_empty_cols.csv

8 列 × **30 行数据**（第 1 行列名行 + 第 2 行起 30 行数据）。列名行里有 **4 个空列名**：

| 列 | 列名 | 取值 | 说明 |
| --- | --- | --- | --- |
| A | （空） | `REF-0001`… | 首列空列名，分隔符文件同样可以识别 |
| B | `Trade Id` | `NEG-E-2026-0001`…`0030` | |
| C | `Counterparty` | `ACME` / `Globex` / `Initech` / `Umbrella` / `Soylent` 循环 | |
| D | （空） | `GROUP-1`…`GROUP-3` | 中间空列名 |
| E | `Notional` | `1002500`… 逐行 +2500 | |
| F | （空） | `leg-A` / `leg-B` 交替 | 中间空列名 |
| G | `Comment` | `第 N 批，批量录入` | 第 7 / 14 / 21 / 28 行为空 → 自动选填把该列判为**选填** |
| H | （空） | `TAG-0001`… | 末列空列名，分隔符文件同样可以识别 |

- 「忽略空列」开（默认）：字段预览只有 `Trade Id` / `Counterparty` / `Notional` / `Comment` 4 列，
  数据预览的 A / D / F / H 整列**灰色斜纹**（文字弱化，表示这几列不会被导入）。
- 「忽略空列」关：4 个空列变成 `$col1` / `$col4` / `$col6` / `$col8`，共 8 列，数据预览对应列为主题**强调色淡底**、字段预览带「空列」徽章。

### negative_no_headers.csv

5 列 × **66 行，没有列名行**（第 1 行就是数据）：

| 列 | 取值 |
| --- | --- |
| 1 | `NEG-N-2026-1001`…`1066` |
| 2 | `2026-01-05`…（逐行 +1 天） |
| 3 | `2`…`6` 循环 |
| 4 | 对手方（同 `empty_cols` 的循环） |
| 5 | `1002500`… 逐行 +2500 |

- 「包含 Headers」勾（默认）：第 1 行会被当成列名（`NEG-N-2026-1001` / `2026-01-05` / `2` / …），只剩 65 行数据——这就是它的负向演示。
- 取消「包含 Headers」（列名行号 = 0）：5 列按 `$col1`…`$col5` 编号，66 行数据从第 1 行开始。

### negative.xlsx 的 2 个 sheet

| # | Sheet | 结构 | 说明 |
| --- | --- | --- | --- |
| 1 | `empty_cols` | 8 列 × 12 行数据（+ 第 1 行列名行） | 与 `negative_empty_cols.csv` 同形状：A / D / F / H 空列名 |
| 2 | `no_headers` | 5 列 × 45 行 | 与 `negative_no_headers.csv` 同形状，第 1 行即数据 |

- **工作簿只识别中间空列**：`empty_cols` 关掉「忽略空列」后只有 D / F 变成 `$col4` / `$col6`，
  首列 A 即使在范围内也始终按**忽略**处理（数据预览整列灰色斜纹），共得到 6 个字段。
- **末列不在范围内**：工作簿的列范围由列名行决定，而 H 列的空列名没有表头单元格，
  因此该列（`TAG-000x`）默认不在预览范围内，把「结束列」设为 8 也不会进入；
  分隔符文件（`negative_empty_cols.csv`）则允许首、尾、中间都能识别。
- `no_headers` 把「包含 Headers」取消后，列范围按内容取到最后一个有数据的列（5 列），45 行全部是数据。

## irs_workbook.xlsx 的 5 个 sheet

| # | Sheet | 结构 | 说明 |
| --- | --- | --- | --- |
| 1 | `说明` | 4 行文本 | 文档页，没有交易块，导入时会失败并演示问题定位 |
| 2 | `IRS.Standard` | 28 列 × 3 行 | 表头在第 1 行，映射 MW/IRS 全部 27 个字段；`Report Timestamp` 为必填业务列（第 3 列），`Extra Ref` 未映射 |
| 3 | `IRS` | 11 列 × 3 行 | 表头在第 3 行、交易字段从第 3 列开始；`Notional` 为公式列 |
| 4 | `OIS` | 11 列 × 1 行 | 表头在第 1 行，无管理列 |
| 5 | `IRS_Wide` | **70 列 × 200 行** | 宽表：左侧 4 个管理列 + 24 个交易列 + 右侧 42 个管理列 |

### IRS.Standard 列结构（28 列）

```
列 1-2    管理列      Case Id、Remark
列 3      业务列      Report Timestamp（必填；公式 =NOW()，Excel 时间格式）
列 4-27   业务列      IRS 全部 24 个交易字段（schema 顺序；固定/浮动利率两列同名 "Rate"）
列 28     未映射列    Extra Ref
```

- 严格模式下定义区为第 1-27 列，与产品定义逐位一致；`Extra Ref` 区外，归入未映射列。
- 两列使用公式，专门用于公式链路验证：
  - `Report Timestamp`（C 列）为 `=NOW()`，单元格格式 `yyyy-mm-dd hh:mm:ss.000`；
  - `Trade Date`（E 列）为 `=TODAY()`，单元格格式 `yyyy-mm-dd`。
- 导入时保存**公式原文 + 缓存值**，`formula_json` 记录 `fields.reportTimestamp = "=NOW()"`、
  `fields.tradeDate = "=TODAY()"`；导出时按批次基线重算，因此这两列输出的是导出时刻重新计算的值
  （易失函数，两次导出结果可能不同，属预期行为）。

### IRS_Wide 列结构（70 列）

```
列 1-4    管理列      Case Id、Remark、Scenario Group、Priority
列 5-28   交易列      IRS 全部 24 个字段（schema 顺序；固定/浮动利率两列同名 "Rate"）
列 29-70  管理列      Booking System … Audit Trail Ref（42 个业务列）
```

- 表头在第 2 行（第 1 行是标题），数据 200 行，全部通过校验。
- `Notional`（交易列）与 `Notional Check`（管理列）为公式列，导入后 `formula_json` 同时记录
  `fields.notional` 与 `managed.Notional Check`，纵向视图显示 `ƒ` 徽标。
- 空值的管理列（`Cap`、`Floor`、`Barrier`、`Notes 3`，以及 7 行一次的 `Compression ID`）
  不会写入 `managed_json`，这是预期行为。

### ccsirs_wide.csv 列结构（70 列）

```
列 1-4    管理列      Case Id、Remark、Scenario Group、Priority
列 5-70   交易列      CCSIRS 全部 66 个字段（schema 顺序；前 50 列为必填列）
```

- 100 行数据全部通过校验；两个 Notional 均为 2 位小数（导出仍为 `1620000.00`）。
- 派生产品的必填列继承基产品定义（CCSIRS 前 50 个业务列必填），因此样例覆盖全部业务列且不留空值；仅管理字段保持可选。

## 走一遍完整流程

1. 启动服务（`run-single.cmd` 或 `java -jar ...`）。
2. 先用 `all_positive.xlsx` / `positive_medium.csv` 建一套自己的产品：产品定义 → 新增基产品 → 快速字段（或导入列名），
   文件里每个 sheet / CSV 的列名即字段名。快速字段会按空值自动把有空格子的列建议为**非必填**，直接采纳即可
   **零问题**导入；手工建字段时记得把有空值的列设为非必填。`positive_medium.csv` 不含空值，全部列都可以设为必填。
3. `/import` 上传 `irs_workbook.xlsx`：
   - 向导会自动跳到第一个可用 sheet（`说明` 无交易块，接着是 `IRS.Standard`），可手动切到 `IRS_Wide` 查看 70 列预览；
   - `说明` sheet 找不到交易块，导入时计入 `PARTIAL`，用于演示问题定位；
   - `IRS.Standard` 用 `IRS` 产品严格模式预览：27 个字段全部映射、`Extra Ref` 未映射；
   - `IRS.Standard` 的 `Report Timestamp` / `Trade Date` 为 `=NOW()` / `=TODAY()`，预览可见 `ƒ` 徽标，导出时重算；
   - `IRS` sheet 自动识别表头第 3 行、交易列从第 3 列开始，`Notional` 显示公式徽标；
3. 上传 `ccsirs_wide.csv`：验证第 3 个产品与 100 行宽表，导入后批次页可分页浏览。
4. 批次页：纵向浏览、编辑、克隆（如 200 行批次克隆 2 条 × 2 份）、导出 CSV。
5. 外部任务：勾选用例 → 「用批量导入工具导入」（未启用外部服务时会提示，可在任务文件夹手工放一个 CSV 再「扫描产出」）。
6. `/outputs` 查看产出导入结果。
7. 快速字段的两个读取选项：用 `negative_empty_cols.csv`、`negative_no_headers.csv` 与
   `negative.xlsx`（`empty_cols` / `no_headers` 两个 sheet）各走一遍——切换「忽略空列」时数据预览里
   空列整列在灰色斜纹 / 强调色淡底之间变化、字段预览出现或消失 `$colN`；取消「包含 Headers」时列名行号变 0、
   所有列按 `$col1…` 自动编号。

## 产品目录（示例数据库）

示例产品目录不再写在 Java 代码里，而是随仓库提供一份预置的 H2 租户库：
`otc-clear-web/src/main/resources/seed/sample-catalogue.mv.db`（含示例字典、`MW` / `CFETS` 产品组、
基产品 `MW/IRS` 27 字段 / `MW/OIS` 22 字段 / `MW/CCSIRS` 70 字段与示例产品，不含任务与批次）。

- 装入方式：`java -Dapp.seed.sample-catalogue=true -jar otc-clear-testdata.jar …`，启动器在上下文创建前把它
  复制成 `data/tenants/<id>/db/otc.mv.db`；目标租户已有库时不会覆盖。
- 集成测试用同一份库（`ac.web.SampleCatalogue` 复制到 `build/test-db`），所以测试夹具与出厂示例完全一致。
- 改样本：起一个带开关的实例 → 在界面上改 → 停服 → 用 `data/tenants/<id>/db/otc.mv.db` 覆盖回该资源文件，
  再跑一次 `gradle build`。