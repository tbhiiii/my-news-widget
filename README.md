# 大马热闻与马股桌面小组件 (Malaysia News & Bursa Widget)

专为马来西亚长辈（白底黑字、超大字体、零广告、高安全性）设计的原生 Android 桌面小组件与阅读 App。

## 核心特点
- **100% 免费无广告、零敏感密钥**：所有新闻与马股数据由 GitHub Actions 每 30 分钟抓取一次并发布为静态 `docs/news.json`（GitHub Pages 托管）。
- **极简安全权限**：Android 客户端仅申请 `INTERNET` 权限，仅发起只读 HTTPS `GET` 请求；点击“查看原文”自动调用手机系统默认浏览器，无内置 WebView。
- **马来西亚本地化**：
  - 覆盖 6 大主流媒体：星洲网、东方日报、中国报、南洋商报、马新社（中/英）、The Star（英文自动翻译为简体中文）。
  - 马股核心行情（富时隆综指 `^KLSE`、Maybank `1155.KL`、大众银行 `1295.KL`、国家能源 `5347.KL`、联昌集团 `1023.KL`），严格采用马来西亚风格：**绿涨红跌**，时间统一为马来西亚时间 (`UTC+8`)。
- **免装 Android Studio**：云端 GitHub Actions 自动编译并输出 `app-debug.apk`。

---

## 3 分钟上线部署清单

1. **创建公开 GitHub 仓库并推送代码**
   - 在 GitHub 新建一个 **Public（公开）** 仓库（例如 `my-news-widget`，公开仓库可无限免费运行 GitHub Actions）。
   - 将本项目代码推送到 `main` 分支。
   - **可选（推荐）**：打开 [android/app/src/main/java/com/mynews/widget/Config.kt](android/app/src/main/java/com/mynews/widget/Config.kt)，将 `DEFAULT_NEWS_JSON_URL` 改为你的 GitHub Pages 地址：
     `https://你的用户名.github.io/仓库名/news.json`
     （不改源码也可以，安装后在 App 右上角「设置」里直接填入即可。）

2. **开启 GitHub Pages 与 Actions 写入权限**
   - 进入仓库 `Settings -> Pages`：
     - **Source** 选择 `Deploy from a branch`
     - **Branch** 选择 `main`，目录选择 `/docs`，点击 `Save`。
   - 进入仓库 `Settings -> Actions -> General`：
     - 在 **Workflow permissions** 选择 `Read and write permissions`，点击 `Save`。

3. **触发一次数据抓取与云端编译**
   - 进入仓库 `Actions` 标签页：
     - 点开 `Update Malaysia News & Stocks` -> 点击 `Run workflow`，等待约 30 秒，之后访问 `https://你的用户名.github.io/仓库名/news.json`（及预览页 `index.html`）即可看到实时数据。
     - 点开 `Build Android APK` -> 点击 `Run workflow`（或推送 `Config.kt` 修改后会自动触发），等待约 2–4 分钟编译完成。

4. **下载安装到父亲手机并添加桌面小组件**
   - 在 `Build Android APK` 运行结果页面的底部 **Artifacts** 下载 `my-news-widget-debug-apk` 并解压得到 `app-debug.apk`。
   - 传到父亲手机安装（如首次安装允许“来自此来源的应用”）。
   - 如未修改 `Config.kt`，打开 App 后点击右上角 **设置**，输入 `https://你的用户名.github.io/仓库名/news.json` 并保存。
   - 回到手机桌面，长按空白处 -> **小组件 (Widgets)** -> 找到 **大马热闻** -> 拖到主屏幕即可（建议大小 4×3 或拉宽拉高）。
