# Allay Launcher

一个原创的 Minecraft 启动器，基于 **Electron + Vue 3** 构建，WinUI on Web 风格 UI。
作者：Echo · 所有权归 Echo

> 版本：v1.0.0（正式版）
> 本项目为独立原创实现，无抄袭。

## 功能

### 游戏版本
- 从 Mojang 官方清单获取全部版本（正式版 / 预览版 / 远古版 / 愚人节版）
- 下载客户端 jar、依赖库（libraries）、natives 并解压
- 资源文件（assets）下载与旧版本虚拟目录映射
- 基于 SHA1 校验的下载与跳过（已存在且匹配则不重复下载）
- 版本继承（`inheritsFrom`）链式合并解析，自动补全缺失父版本
- Java 自动探测（JAVA_HOME / PATH / 常见安装目录 / 注册表），按版本要求择优，缺失时自动下载 Adoptium JRE
- 按 CPU 架构（x64 / arm64 / x86）正确选择 natives

### 模组加载器
- **Forge / NeoForge / Fabric / Quilt / OptiFine** 安装
- 加载器版本列表带**兼容性与状态标注**（推荐 / 最新 / 测试版）
- 某个加载器对所选版本不支持时显示"无"

### 账户
- **Microsoft 正版登录**（OAuth 设备码流程，自动打开浏览器）
- **LittleSkin 登录**（Yggdrasil 协议，authlib-injector 注入）
- **离线账户**（可改昵称 + 自定义头像）

### 资源下载
- 模组 / 整合包 / 材质包 / 光影 / 数据包
- 来源：**Modrinth + CurseForge** 双源聚合、跨源同名合并
- **实时搜索** + 按游戏版本 / 加载器筛选
- 模组前置依赖自动补全
- **整合包一键安装**：支持 Modrinth（.mrpack）与 CurseForge（manifest.json），自动装好基础版本 + 加载器 + 全部模组到独立实例
- 加载动画（启动器 logo 呼吸效果）

### 实例与启动
- **版本隔离**：每个版本独立的存档 / 模组 / 配置 / 资源包 / 光影，大文件（versions / libraries / assets）共享
- 启动时用 `javaw.exe` 避免黑窗
- **崩溃分析**：游戏异常退出时自动解析 crash-report / latest.log，中文给出原因与解决建议

### 个性化
- 多主题切换、毛玻璃、背景图片 / 视频 / 音乐

### 网络
- **DoH（DNS over HTTPS）解析**，绕开可能被污染的本地 DNS
- **Happy Eyeballs 双栈连接**，自动选择可用地址族
- gzip 自动解压（镜像大 JSON 提速约 10 倍）
- 镜像节点失效时自动回退官方源

## 目录结构

```
Allay-Launcher/
├── electron/                 # Electron 主进程
│   ├── main.js              # 入口，创建窗口
│   ├── preload.js           # IPC 桥接
│   └── services/            # 后端服务
├── src/                     # Vue 3 渲染进程
│   ├── main.js              # Vue 入口
│   ├── App.vue              # 主布局
│   ├── router/
│   │   └── index.js         # 路由
│   └── views/               # 页面组件
├── index.html               # HTML 模板
├── vite.config.js           # Vite 配置
└── package.json             # 构建配置（含 electron-builder 设置）
```

## 构建与运行

```bash
# 安装依赖
npm install

# 开发模式运行
npm run dev

# 或同时启动 Vite + Electron
npm run electron:dev
```

## 使用说明

- **正版登录**：在"账户"页点击 Microsoft 登录，按提示在浏览器完成设备码授权。
- **下载游戏**：在"下载"页选分类与版本，选加载器后一键安装。
- **下载模组**：搜索或浏览热门，可在详情页选择"安装到"哪个版本（或全局）。
- **整合包**：在"整合包"分类点开，一键安装到独立实例。
- **版本隔离**：设置页可开关，默认开启。
- **离线登录**：默认使用离线账户，玩家名即离线 UUID 的生成依据。

## 发布

```bash
# 打包为 Portable EXE（Windows）
npm run electron:build:win

# 输出目录：dist_portable/
```

## 许可

本项目以 GNU General Public License v3.0-only（GPL-3.0-only）发布，完整条款见 [LICENSE](LICENSE)。

界面所用组件库 [WinUIonWeb](https://github.com/Furry-Xiyi/WinUIonWeb) 同样为 GPL-3.0-only，因此本项目整体按相同许可证发布。

### 用到的开源组件

- [Lodestone](https://github.com/mattzh72/lodestone)（MIT）——「3D 投影工坊」的整套渲染：解析后的方块交给它做方块模型 / 纹理图集 / 分块网格 / 遮挡剔除 / 透明与自发光，默认资源包（约 2.9MB）已内置在 `src/assets/lodestone-pack`，不联网。
- [three.js](https://github.com/mrdoob/three.js)（MIT）—— Lodestone 的渲染后端（peer dependency）。
- [cubiomes](https://github.com/Cubitect/cubiomes)（MIT）——「3D 世界探索」中群系 / 结构的生成算法（由内嵌页面调用）。
- WinUIonWeb（GPL-3.0-only）—— 界面组件库。
- 投影文件（.litematic / .schematic / .schem / .nbt）的 NBT 与格式解析为项目内自研实现（`electron/services/SchematicReader.js`），解析结果再转成 Lodestone 的 `Structure`。
