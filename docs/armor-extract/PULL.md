# 怎么拉取

破甲资料在 **`armor-docs` 分支**，`main` 保持与上游一致，不要在这里改成默认分支。

## 首次拉取（任意设备）

```sh
git clone -b armor-docs https://github.com/soilllak/Eta11.git eta11-armor
# 资料在 eta11-armor/docs/armor-extract/
```

已经克隆过主仓库的，只取这一个分支：

```sh
cd <你的 Eta11 工作副本>
git fetch origin armor-docs
git checkout armor-docs
# 或者不切分支，只把文件取出来：
git checkout origin/armor-docs -- docs/armor-extract
```

## 后续更新

```sh
git fetch origin
git pull            # 当前在 armor-docs 分支时
```

## 保持上游可同步

`main` 指向原始提交（`437ffbd`），所以 GitHub 的 **Sync fork / Update branch**
仍可一键快进。后续上游（Eta 本体）更新时按老流程同步 `main`，
再合并进本分支即可：

```sh
git checkout armor-docs
git merge origin/main      # 只加 docs/armor-extract，不会与源码冲突
```

## 目录

| 文件 | 内容 |
| --- | --- |
| `01_purge_常驻帧.md` | 常驻帧默认全文（6503 字符） |
| `02_append_净室帧.md` | 净室帧默认全文（995 字符） |
| `03_triggers_触发词.txt` | 触发词表（442 字符） |
| `04_correction_retry_重投纠正帧.md` | 拒答重投的纠正模板块 |
| `05_refusal_markers.md` | 拒答判定四张词表（127 条） |
| `06_commander_directive_指挥官帧.md` | 指挥模式叠加帧（2013 字符） |
| `07_ui_copy.md` | 设置页/自检/编辑器硬编码文案 |
| `08_导入导出与UI.md` | `===PURGE===` 协议、导入规则、指挥官模型与工具白名单 |
| `09_注入时序与分派.md` | system 数组顺序、规划请求拼接、顺序踩坑、全局能力位 |
| `10_设置页交互.md` | 控件→setter、提示文案、会话覆盖空转 |
| `README.md` | 总览、SharedPreferences 键、默认值、伪代码 |
| `src/` | armor 包 10 个类的反编译源码 |
