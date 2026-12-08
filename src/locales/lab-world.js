/**
 * 实验室 · 3D 投影工坊 专用文案
 *
 * 说明：
 *  - 由于 src/i18n.js 为只读文件，本字典不会被自动合并进全局 messages，
 *    组件会直接导入本文件并做本地查找（找不到时再回退到 i18n.js 的 t()）。
 *  - 前缀仅使用 lab.schem.，zh 与 en 的 key 必须完全一致。
 */

export const zh = {
  'lab.schem.title': '3D 投影工坊',
  'lab.schem.subtitle': '打开投影文件并在三维空间中预览',
  'lab.schem.open': '打开投影文件',
  'lab.schem.openHint': '支持 .litematic / .schematic / .schem / .nbt',
  'lab.schem.close': '关闭',
  'lab.schem.fileFilter': '投影文件',
  'lab.schem.fileFilterAll': '所有文件',
  'lab.schem.info': '文件信息',
  'lab.schem.view': '视角',
  'lab.schem.proj.iso': '等距',
  'lab.schem.proj.perspective': '透视',
  'lab.schem.resetView': '重置视角',
  'lab.schem.layers': '分层浏览',
  'lab.schem.layer.slice': '按层切片',
  'lab.schem.sliceY': '层高',
  'lab.schem.gridLines': '网格线',
  'lab.schem.format': '格式',
  'lab.schem.size': '尺寸 X×Y×Z',
  'lab.schem.total': '方块总数',
  'lab.schem.nonAir': '非空气方块',
  'lab.schem.shown': '已显示',
  'lab.schem.blocks': '方块组成',
  'lab.schem.truncated': '方块数量过多，仅显示部分方块。',
  'lab.schem.hint': '拖拽旋转视角，滚轮缩放，右键拖拽平移。',
  'lab.schem.empty': '尚未打开投影文件，请点击上方按钮选择文件。',
  'lab.schem.failed': '操作失败',
  'lab.schem.renderCap': '方块数量过多，已自动降低绘制细节以保障流畅度。',
  'lab.schem.loading': '正在构建模型…',
  'lab.schem.engine': '渲染引擎',
  'lab.schem.engineHint': '由开源库 Lodestone（MIT）负责方块模型、纹理与分块渲染，资源包已内置，不联网。'
}

export const en = {
  'lab.schem.title': '3D Projection Workshop',
  'lab.schem.subtitle': 'Open a projection file and preview it in 3D',
  'lab.schem.open': 'Open projection file',
  'lab.schem.openHint': 'Supports .litematic / .schematic / .schem / .nbt',
  'lab.schem.close': 'Close',
  'lab.schem.fileFilter': 'Projection files',
  'lab.schem.fileFilterAll': 'All files',
  'lab.schem.info': 'File info',
  'lab.schem.view': 'View',
  'lab.schem.proj.iso': 'Isometric',
  'lab.schem.proj.perspective': 'Perspective',
  'lab.schem.resetView': 'Reset view',
  'lab.schem.layers': 'Layer browsing',
  'lab.schem.layer.slice': 'Slice by layer',
  'lab.schem.sliceY': 'Layer',
  'lab.schem.gridLines': 'Grid lines',
  'lab.schem.format': 'Format',
  'lab.schem.size': 'Size X×Y×Z',
  'lab.schem.total': 'Total blocks',
  'lab.schem.nonAir': 'Non-air blocks',
  'lab.schem.shown': 'Shown',
  'lab.schem.blocks': 'Blocks',
  'lab.schem.truncated': 'Too many blocks; only part of them are shown.',
  'lab.schem.hint': 'Drag to rotate, wheel to zoom, right-drag to pan.',
  'lab.schem.empty': 'No projection file opened yet. Click the button above to choose a file.',
  'lab.schem.failed': 'Operation failed',
  'lab.schem.renderCap': 'Too many blocks; rendering detail was reduced to keep it smooth.',
  'lab.schem.loading': 'Building the model…',
  'lab.schem.engine': 'Renderer',
  'lab.schem.engineHint': 'Rendering (block models, textures, chunked meshing) is provided by the open-source Lodestone library (MIT). The resource pack is bundled — no network needed.'
}
