# 应用图标生成器

重新生成 ClicKey 启动器图标的全部 Android 资源。

## 用法

```bash
cd design/icon
python3 pixel.py x ../../app/src/main/res
```

脚本会覆盖写入：

- `app/src/main/res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png`（legacy 方形）
- `app/src/main/res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher_round.png`（legacy 圆形）
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`（自适应图标）
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
- `app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml`

## 文件

| 文件 | 作用 |
|---|---|
| `geom.py` | 路径几何：圆角矩形、胶囊、圆、四角星，全部用三次贝塞尔（不含 `A` 弧线命令，VectorDrawable 兼容） |
| `geom2.py` | Catmull-Rom → 贝塞尔，用于平滑闭合轮廓 |
| `minimal.py` | 图形定义与比例系统（`U=26` 间距单位，所有间距与圆角由此派生） |
| `pixel.py` | 适配计算 + 资源导出 |

## 关键约束

**Android 自适应图标规范（API 26+）**

- 每个图层 108×108dp
- 启动器遮罩只显示中心 72×72dp
- 官方关键线圆为 66dp 直径

`pixel.py` 中的适配逻辑：

- `SAFE_R` = 66dp 关键线圆半径（建议线）
- `HARD_R` = 72dp 可见裁切圆半径（硬边界，超出必被裁）
- 机身按 `ink_points()`（含描边宽度）计算最小外接圆，再缩放到 `HARD_R - |偏移|`，
  因此左移/上移后仍然不会超出 72dp 裁切区
- 星芒不参与机身缩放计算，单独定位并强制与机身保持 16px 间隙

**验证**

`pixel.py` 导出时会打印关键指标：

```
fit k=0.581 centre=(217,205) keyline_r=156.4 spark_gap=4.4px
```

改动画布后请确认 `spark_gap` 大于 0，且用 `pixel_qa.py` 校验墨迹不超出 72dp 圆。
