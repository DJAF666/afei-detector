# 阿飞检测版本与 GitHub 更新约定

## 基础版本

- 从本轮开始，显示版本 `1.00` 为底层基础版本，内部安装版本号 `versionCode=4`。
- 旧交付曾使用显示版本 1.1/1.2；内部版本号继续递增，所以 1.00 可以覆盖旧包，不改包名和签名身份。
- 此后显示版本依次递增，例如 1.01、1.02；内部 `versionCode` 必须严格递增，不重复或回退。
- 1.01/code5 为首次连接兼容修复：保留 1.00 基线，不覆盖旧 Release；版本信息和 APK 使用 GitHub 官方资产 API 下载，避免设备无法连接 github.com 下载入口时失败，不使用第三方代理。
- 应用以内部版本号比较：GitHub 存在更高版本显示“当前为旧版本”，同版或远端较旧显示“当前为新版本”；联网失败必须显示检查失败，不冒充最新版。

## 发布渠道与边界

- 已获用户授权，源码和安装包均同步至公开仓库 `DJAF666/afei-detector`。
- APK 不内置 GitHub PAT、登录会话或其他凭据；匿名访问正式 Release。
- 每次更新先完成现有构建和回归，再同步指定源码提交，最后发布与该提交匹配的 Release。
- 不向公开仓库放入签名私钥/证书库、PAT、设备日志、原始检测详情或本地分析临时产物。
- 后续 APK 必须沿用当前签名身份；换机器时需安全迁移本地签名材料，不能把新生成签名的 APK 当作覆盖更新。
- `release.py` 不提交、不推送源码，也不上传工作目录；只上传构建 APK 和更新元信息。仅明确排除既有未跟踪文档 `docs/prd/mrpcs-detector-analysis.md`；它保留在本地，不上传。其他未跟踪文件必须先核对，不能带着未同步源码发布 APK。
- 禁止覆盖既有版本 tag 或 Release 资产；失败保留草稿供核对，不使用 `--clobber`，不自动删除远端对象。

## Release 契约

- tag 等于 `v` 加显示版本，例如 `v1.00`；标题为“阿飞检测 1.00”。
- 正式发布设置为 GitHub Latest，不能是 draft 或 prerelease。
- 安装包实际资产名固定 `afei-detector.apk`，网页显示 label 为 `阿飞检测.apk`。
- 同时上传 UTF-8 无 BOM 的 `update.properties`，仅含六字段：`packageName`、`versionCode`、`versionName`、`tag`、`apkSize`、`sha256`。
- APK 大小、包名、版本、完整性摘要和签名须核对；应用下载到私有缓存，验证成功后跳转系统安装确认，不绕过用户确认。

## 操作

在工程根目录运行：

```powershell
python -B -X utf8 build.py --test-only --test-native
python -B -X utf8 build.py
python -B -X utf8 release.py --prepare-only
```

`--prepare-only` 仅核对当前本地 APK 与清单版本，并写入 `build/update.properties`，不联网、不提交、不上传。

将明确属于本次更新的源码、测试和发布脚本提交并推送后，确认本地 `HEAD`、`origin/main` 和 GitHub `main` 一致，再明确发布：

```powershell
python -B -X utf8 release.py --publish
```

发布脚本会再次运行完整 `build.py`，核对源码没有在构建中改变，创建指向该提交的草稿，上传并核验两个资产的名称、大小及 GitHub 提供的摘要，然后转正式发布并设置为 Latest。

旧 Release 没有更新元信息时，只允许 `1.00/code4` 的一次基础迁移；此后依据最新元信息检查显示版本和内部版本号均递增。发布过程中如失败，先检查保留草稿，不盲目重复建同名 Release。

## 明确恢复草稿

GitHub 的按 tag 查询接口不保证返回草稿；发布脚本按分页 Release 列表识别同名正式版本和草稿。已存在草稿不会被普通 `--publish` 覆盖。

核对草稿 ID 后，可明确恢复：

```powershell
python -B -X utf8 release.py --resume-draft 489782954
```

ID 仅为本次失败草稿的记录，后续应使用当次实际 ID。恢复要求草稿未发布、不是预发布，tag 与当前版本一致，`target_commitish` 与已同步的本地 HEAD 完全相同。脚本不会修改草稿 target 或 tag。

如需人工调整尚无资产的草稿 target，PATCH 时同时明确传入 `tag_name` 和 `target_commitish`，并重新读取校验；不能改动已存在的 Git tag 或正式 Release。

恢复仅接受资产为空的草稿，仍会完整构建后上传。草稿只要已有任何资产就会停止并要求人工核对，不续传、不替换，也不覆盖。回归命令：`python -B -X utf8 test/release_test.py`。
