# 官网维护 / Website maintenance

独立静态站点，中文 `/`、英文 `/en/`，共享 CSS/JS/图片。没有 npm、前端构建或后端。页面正文、语言导航、下载在禁用 JS 时仍可用；JS 仅用于手动主题选择。截图沿用主仓库当前 README 标注的 KernelSU 真机素材，更新图片时请核对来源及隐私。

## 本地预览

安装 librsvg2-bin（macOS 可用 Homebrew librsvg），Python 3.10+；在仓库根目录执行：

```sh
bash site/prepare.sh
python3 -m http.server 8000 --directory _pages
```

打开 http://localhost:8000/ 与 /en/。准备步骤只复制明确允许的资源、将现有 Social Preview SVG 转为 PNG、检查相对链接和 SEO 元数据，不编译应用。再次执行前自行移走或清理此前生成的 _pages。请勿提交该目录。

## 上线

1. 审核 Draft PR，CI 全部通过后由维护者合并。
2. Settings → Pages → Build and deployment → Source 选择 GitHub Actions。
3. Actions → AdBlock Pro website → Run workflow，选择 main。只有 main 手动触发才有部署权限；PR 只生成预览 artifact，不部署。
4. 验证 https://ccmra404.github.io/AdBlock-Pro/ 和 /en/、分享图片与 sitemap.xml。通过后再在仓库 About / README 添加官网链接。更新站点或截图后重新手动触发即可。

## 搜索收录

中英文 URL 各自 canonical，互相 hreflang，包含 SoftwareApplication JSON-LD 与 OG/Twitter 卡片。没有虚构评分、版本统计或分析追踪。使用 Google Search Console URL 前缀属性和 Bing Webmaster Tools，取得验证 meta 后填入两份 HTML 的注释位置，或按平台要求增加验证文件及部署白名单。提交 https://ccmra404.github.io/AdBlock-Pro/sitemap.xml。项目站点处于子路径，robots.txt 只有域名根路径有效，因此不放误导性的子目录 robots.txt。不承诺排名或收录时间。

## 边界

release.yml 显式复制安装包文件，site/ 和 docs/assets 不在模块 ZIP 中；新增 workflow 文件会按现有规则触发 ARM64 PR 回归构建，但不改变正式发布逻辑。网站下载只指向 GitHub Releases latest，无硬编码版本号。静态页面维护时需同步中文与英文。部署回退可撤销站点提交后重新手动部署，或由维护者取消 Pages 发布；不影响模块。
