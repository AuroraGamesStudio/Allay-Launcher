<template>
  <div class="schem-tool">
    <!-- ==================== 工具栏 ==================== -->
    <div class="st-toolbar">
      <Button Style="AccentButtonStyle" :IsEnabled="!busy" :Content="tt('lab.schem.open')" @Click="openFile" />

      <div v-if="info" class="st-file">
        <span class="st-file-name st-mono" :title="info.file">{{ info.name }}</span>
        <span class="st-badge st-mono">{{ info.format }}</span>
      </div>
      <div v-else class="st-field st-field-grow">
        <span class="st-label st-muted">{{ tt('lab.schem.openHint') }}</span>
      </div>

      <Button v-if="info" :IsEnabled="!busy" :Content="tt('lab.schem.close')" @Click="clearFile" />
    </div>

    <!-- ==================== 主体 ==================== -->
    <div class="st-main">
      <div ref="wrapEl" class="st-canvas-wrap">
        <canvas
          ref="canvasEl"
          class="st-canvas"
          @mousedown="onDown"
          @mousemove="onMove"
          @mouseup="onUp"
          @mouseleave="onLeave"
          @wheel.prevent="onWheel"
          @contextmenu.prevent
        ></canvas>

        <div v-if="!info" class="st-empty">{{ tt('lab.schem.empty') }}</div>
        <div v-else-if="busy || loadingModel" class="st-empty">{{ tt('lab.schem.loading') }}</div>

        <div v-if="info && info.truncated" class="st-trunc">{{ tt('lab.schem.truncated') }}</div>
        <div v-if="notice" class="st-notice">{{ notice }}</div>

        <div class="st-legend st-muted">{{ tt('lab.schem.hint') }}</div>
      </div>

      <!-- ==================== 侧栏 ==================== -->
      <aside class="st-side">
        <!-- 文件信息 -->
        <div v-if="info" class="st-group">
          <div class="st-group-title">{{ tt('lab.schem.info') }}</div>
          <div class="st-stats">
            <div class="st-kv">
              <span class="st-muted">{{ tt('lab.schem.format') }}</span>
              <span class="st-mono">{{ info.format }}</span>
            </div>
            <div class="st-kv">
              <span class="st-muted">{{ tt('lab.schem.size') }}</span>
              <span class="st-mono">{{ info.sizeX }} x {{ info.sizeY }} x {{ info.sizeZ }}</span>
            </div>
            <div class="st-kv">
              <span class="st-muted">{{ tt('lab.schem.total') }}</span>
              <span class="st-mono">{{ info.total }}</span>
            </div>
            <div class="st-kv">
              <span class="st-muted">{{ tt('lab.schem.nonAir') }}</span>
              <span class="st-mono">{{ info.nonAir }}</span>
            </div>
            <div v-if="info.truncated" class="st-kv">
              <span class="st-muted">{{ tt('lab.schem.shown') }}</span>
              <span class="st-mono">{{ info.shown }}</span>
            </div>
          </div>
        </div>

        <!-- 方块组成 -->
        <div v-if="blockList.length" class="st-group">
          <div class="st-group-title">{{ tt('lab.schem.blocks') }}</div>
          <div class="st-colors">
            <div v-for="b in blockList" :key="b.block" class="st-block-row">
              <span class="st-block-dot" :style="{ background: b.color }"></span>
              <span class="st-block-name st-mono" :title="b.block">{{ shortName(b.block) }}</span>
              <span class="st-block-count st-mono">{{ b.count }}</span>
            </div>
          </div>
        </div>

        <!-- 视角 -->
        <div class="st-group">
          <div class="st-group-title">{{ tt('lab.schem.view') }}</div>
          <CheckBox
            :IsChecked="gridLines"
            :Content="tt('lab.schem.gridLines')"
            @update:IsChecked="gridLines = $event === true"
          />
          <Button :Content="tt('lab.schem.resetView')" @Click="resetView" />
        </div>

        <!-- 渲染引擎 -->
        <div class="st-group">
          <div class="st-group-title">{{ tt('lab.schem.engine') }}</div>
          <div class="st-engine">
            <span class="st-engine-name">Lodestone</span>
            <span class="st-engine-tag">MIT</span>
          </div>
          <div class="muted st-engine-hint">{{ tt('lab.schem.engineHint') }}</div>
        </div>
      </aside>
    </div>
  </div>
</template>

<script setup>
/**
 * SchematicTool —— 3D 投影工坊（投影文件预览器）
 *
 * 渲染完全交给开源库 Lodestone（MIT，https://github.com/mattzh72/lodestone）：
 * 它负责方块模型、纹理图集、透明/自发光、分块网格与遮挡剔除，项目内置它的
 * 默认资源包（src/assets/lodestone-pack），不联网、不嵌入网页。
 *
 * 本组件只负责：调用主进程解析投影文件 → 组装 Lodestone Structure →
 * 相机控制（拖拽旋转 / 滚轮缩放 / 右键平移）与界面。
 */
import { ref, reactive, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { t, locale } from '../../i18n.js'
import { zh as labZh, en as labEn } from '../../locales/lab-world.js'
import { loadLodestoneResources, getDefaultBlockProps } from '../../services/lodestonePack.js'
import { readProjectionBuffer } from '../../../electron/services/SchematicReaderCore.js'

const isAndroid = typeof window !== 'undefined' && window.__PLATFORM === 'android'

/* ---------- 本地文案（lab-world.js 优先，其次回退 i18n.js） ---------- */
function tt(key, params) {
  const dict = locale.value === 'en-US' ? labEn : labZh
  let text = dict[key]
  if (text == null) text = labZh[key]
  if (text == null) return t(key, params)
  if (params) {
    for (const k of Object.keys(params)) text = text.split(`{${k}}`).join(String(params[k]))
  }
  return text
}

/* ---------- 文件信息 ---------- */
const info = ref(null)
const busy = ref(false)
const loadingModel = ref(false)
const notice = ref('')

const blockList = computed(() => info.value?.blocks || [])

function shortName(block) {
  return String(block || '').replace(/^minecraft:/, '')
}

/* ---------- 画布与渲染器 ---------- */
const wrapEl = ref(null)
const canvasEl = ref(null)
const gridLines = ref(false)

let StructureCtor = null
let RendererCtor = null
let resources = null
let renderer = null
let structure = null
let ro = null
let rafId = 0
let renderScheduled = false

/* ---------- 相机 ---------- */
const FOV = 45
const view = reactive({ yaw: 0.72, pitch: 0.5, zoom: 1 })
const pan = reactive({ x: 0, y: 0 })
let lastDistance = 10

function modelSize() {
  if (!structure) return [1, 1, 1]
  const s = structure.getSize()
  return [s[0] || 1, s[1] || 1, s[2] || 1]
}

function applyCamera() {
  if (!renderer || !structure) return
  const [sx, sy, sz] = modelSize()
  const cx = sx / 2
  const cy = sy / 2
  const cz = sz / 2
  const radius = Math.max(sx, sy, sz, 1)
  const dist = (radius * 2.6) / Math.max(0.25, view.zoom)
  lastDistance = dist
  const p = Math.max(-1.35, Math.min(1.35, view.pitch))
  const cp = Math.cos(p)
  const pos = [
    cx + Math.sin(view.yaw) * cp * dist,
    cy + Math.sin(p) * dist,
    cz + Math.cos(view.yaw) * cp * dist
  ]
  renderer.lookAt(pos, [cx + pan.x, cy + pan.y, cz])
}

function draw() {
  if (!renderer) return
  renderer.drawStructure()
  if (gridLines.value) renderer.drawGrid()
}

function scheduleRender() {
  if (renderScheduled) return
  renderScheduled = true
  rafId = requestAnimationFrame(() => {
    renderScheduled = false
    applyCamera()
    draw()
  })
}

/* ---------- 视口 ---------- */
function syncViewport() {
  const el = canvasEl.value
  if (!el || !renderer) return
  const w = el.clientWidth || 1
  const h = el.clientHeight || 1
  const dpr = Math.min(2, window.devicePixelRatio || 1)
  renderer.setViewport(0, 0, w, h, dpr)
}

/* ---------- 初始化 Lodestone ---------- */
async function ensureLodestone() {
  if (RendererCtor && resources) return
  const mod = await import('@mattzh72/lodestone')
  StructureCtor = mod.Structure
  RendererCtor = mod.ThreeStructureRenderer
  resources = await loadLodestoneResources()
}

function buildStructure(res) {
  const s = new StructureCtor([res.sizeX || 1, res.sizeY || 1, res.sizeZ || 1])
  const palette = res.palette || []
  const flat = res.voxels || []
  for (let i = 0; i + 3 < flat.length; i += 4) {
    const entry = palette[flat[i + 3]]
    const name = entry && entry.block
    if (!name || name === 'minecraft:air') continue
    s.addBlock([flat[i], flat[i + 1], flat[i + 2]], name, getDefaultBlockProps(name))
  }
  return s
}

function kickSettle(ms = 8000) {
  const until = Date.now() + ms
  const tick = () => {
    if (!renderer) return
    applyCamera()
    draw()
    if (Date.now() < until) requestAnimationFrame(tick)
  }
  requestAnimationFrame(tick)
}

function createRenderer() {
  renderer = new RendererCtor(canvasEl.value, structure, resources, {
    antialias: true,
    asyncBuild: true,
    asyncChunkBuildTimeMs: 10,
    // 深色天空 + 去掉暖色雾，和启动器界面一致
    sunlight: {
      sky: {
        zenithColor: [0.035, 0.045, 0.07],
        horizonColor: [0.065, 0.08, 0.11],
        groundColor: [0.02, 0.025, 0.04],
        sunGlowIntensity: 0,
        stars: { enabled: false }
      },
      fog: { color: [0.02, 0.03, 0.05], density: 0 },
      postProcess: { enabled: false }
    }
  })
  renderer.setFOV(FOV)
  // 关掉默认的暖色天空 / 太阳光斑，改用启动器的深色背景
  try {
    renderer.renderer.setClearColor(0x0b0f14, 1)
    if (renderer.skyMesh) renderer.skyMesh.visible = false
    if (renderer.sunDisc) {
      if (renderer.overlayScene) renderer.overlayScene.remove(renderer.sunDisc)
      renderer.sunDisc = null
    }
  } catch {
    /* 忽略：不同版本内部字段可能变化 */
  }
  const baseOverlay = renderer.setOverlayVisibility.bind(renderer)
  renderer.setOverlayVisibility = (opts) => baseOverlay({ ...(opts || {}), sunDisc: false })
  syncViewport()
  // 异步分块建网格：持续重绘一段时间，等所有分块的网格建完
  kickSettle(9000)
}

function disposeRenderer() {
  if (renderer) {
    try {
      renderer.dispose()
    } catch {
      /* 忽略 */
    }
    renderer = null
  }
  structure = null
}

/* ---------- 交互：拖拽旋转 / 右键平移 / 滚轮缩放 ---------- */
const drag = reactive({ active: false, mode: '', lx: 0, ly: 0 })
const ZOOM_MIN = 0.25
const ZOOM_MAX = 5

function worldPerPixel() {
  const el = canvasEl.value
  const h = el ? el.clientHeight || 1 : 1
  return (2 * lastDistance * Math.tan((FOV * Math.PI) / 360)) / h
}

function onDown(e) {
  drag.active = true
  drag.mode = e.button === 2 ? 'pan' : 'rotate'
  drag.lx = e.offsetX
  drag.ly = e.offsetY
}

function onMove(e) {
  if (!drag.active) return
  const dx = e.offsetX - drag.lx
  const dy = e.offsetY - drag.ly
  drag.lx = e.offsetX
  drag.ly = e.offsetY
  if (drag.mode === 'pan') {
    const k = worldPerPixel()
    pan.x -= dx * k
    pan.y += dy * k
  } else {
    view.yaw -= dx * 0.008
    view.pitch = Math.max(-1.35, Math.min(1.35, view.pitch + dy * 0.006))
  }
  scheduleRender()
}

function onUp() {
  drag.active = false
}

function onLeave() {
  drag.active = false
}

function onWheel(e) {
  const factor = e.deltaY < 0 ? 1.12 : 1 / 1.12
  view.zoom = Math.min(ZOOM_MAX, Math.max(ZOOM_MIN, view.zoom * factor))
  scheduleRender()
}

function resetView() {
  view.yaw = 0.72
  view.pitch = 0.5
  view.zoom = 1
  pan.x = 0
  pan.y = 0
  scheduleRender()
}

/* ---------- 打开 / 关闭投影文件 ---------- */
async function openFile() {
  const api = window.electronAPI
  if (!api || typeof api.openFilePicker !== 'function' || typeof api.schematicOpen !== 'function') {
    flash(tt('lab.schem.failed'))
    return
  }
  busy.value = true
  try {
    const files = await api.openFilePicker([
      { name: tt('lab.schem.fileFilter'), extensions: ['litematic', 'schematic', 'schem', 'nbt', 'snbt'] },
      { name: tt('lab.schem.fileFilterAll'), extensions: ['*'] }
    ])
    if (!files || !files.length) return
    await loadFile(files[0])
  } catch (e) {
    flash(tt('lab.schem.failed'))
  } finally {
    busy.value = false
  }
}

/* ---------- 安卓端：读字节 → 复用同一份解析核心 ---------- */
const ANDROID_MAX_BYTES = 96 * 1024 * 1024

async function readSchematicOnAndroid(filePath) {
  const api = window.electronAPI
  const b64 = await api.readFileBase64(filePath, ANDROID_MAX_BYTES)
  if (!b64 || typeof b64 !== 'string') return { success: false, message: '读取文件失败' }
  const bin = atob(b64)
  const bytes = new Uint8Array(bin.length)
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i)
  const name = String(filePath).split('/').pop() || 'schematic'
  const dot = name.lastIndexOf('.')
  const ext = dot >= 0 ? name.slice(dot).toLowerCase() : ''
  return readProjectionBuffer(bytes, ext, name)
}

async function loadFile(filePath) {
  const api = window.electronAPI
  loadingModel.value = true
  try {
    const res = isAndroid
      ? await readSchematicOnAndroid(filePath)
      : await api.schematicOpen(filePath)
    if (!res || res.success === false || res.error) {
      info.value = null
      disposeRenderer()
      flash(res && (res.message || res.error) ? res.message || res.error : tt('lab.schem.failed'))
      return
    }
    await ensureLodestone()
    const next = buildStructure(res)
    info.value = res
    if (!renderer) {
      structure = next
      createRenderer()
    } else {
      structure = next
      renderer.setStructure(next)
      kickSettle(9000)
    }
    syncViewport()
    resetView()
  } catch (e) {
    console.error('[SchematicTool] 渲染失败', e)
    flash(String((e && e.message) || e))
  } finally {
    loadingModel.value = false
  }
}

function clearFile() {
  info.value = null
  disposeRenderer()
}

/* ---------- 提示条 ---------- */
let noticeTimer = 0
function flash(msg) {
  notice.value = msg
  clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => {
    notice.value = ''
  }, 2600)
}

/* ---------- 监听 ---------- */
watch(gridLines, () => scheduleRender())

/* ---------- 生命周期 ---------- */
onMounted(() => {
  if (wrapEl.value && typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(() => {
      syncViewport()
      scheduleRender()
    })
    ro.observe(wrapEl.value)
  }
  window.addEventListener('resize', onWindowResize)
})

function onWindowResize() {
  syncViewport()
  scheduleRender()
}

onBeforeUnmount(() => {
  if (rafId) cancelAnimationFrame(rafId)
  clearTimeout(noticeTimer)
  if (ro) ro.disconnect()
  window.removeEventListener('resize', onWindowResize)
  disposeRenderer()
})
</script>

<style scoped>
.schem-tool {
  display: flex;
  flex-direction: column;
  gap: 12px;
  color: var(--text);
  min-height: 0;
}

/* ---------- 工具栏 ---------- */
.st-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 10px;
}
.st-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.st-field-grow {
  flex: 1;
  min-width: 200px;
}
.st-label {
  font-size: 12px;
  color: var(--text-muted);
}
.st-file {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
}
.st-file-name {
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.st-badge {
  flex: 0 0 auto;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  text-transform: uppercase;
  background: var(--accent-soft);
  border: 1px solid var(--accent);
  color: var(--text);
}
.st-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

/* ---------- 主体布局 ---------- */
.st-main {
  display: flex;
  gap: 12px;
  min-height: 420px;
  height: 62vh;
}
.st-canvas-wrap {
  position: relative;
  flex: 1;
  min-width: 0;
  border: 1px solid rgba(var(--border-rgb), 0.8);
  border-radius: 10px;
  overflow: hidden;
  background: rgba(var(--surface-rgb), 0.6);
}
.st-canvas {
  display: block;
  width: 100%;
  height: 100%;
  cursor: grab;
  background: transparent;
}
.st-canvas:active {
  cursor: grabbing;
}
.st-empty {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  font-size: 13px;
  color: var(--text-muted);
  pointer-events: none;
}
.st-trunc {
  position: absolute;
  top: 10px;
  right: 10px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 11px;
  color: var(--text);
  background: rgba(var(--surface-alt-rgb), 0.9);
  border: 1px solid rgba(var(--border-rgb), 0.9);
  pointer-events: none;
}
.st-notice {
  position: absolute;
  top: 10px;
  left: 50%;
  transform: translateX(-50%);
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 12px;
  background: var(--accent-soft);
  border: 1px solid var(--accent);
  color: var(--text);
  max-width: 80%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.st-legend {
  position: absolute;
  left: 10px;
  bottom: 10px;
  font-size: 11px;
  pointer-events: none;
}
.st-muted {
  color: var(--text-muted);
}

/* ---------- 侧栏 ---------- */
.st-side {
  width: 260px;
  flex: 0 0 260px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  overflow-y: auto;
}
.st-group {
  border: 1px solid rgba(var(--border-rgb), 0.8);
  border-radius: 10px;
  padding: 10px;
  background: rgba(var(--surface-alt-rgb), 0.5);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.st-group-title {
  font-size: 12px;
  color: var(--text-muted);
}
.st-colors {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 260px;
  overflow-y: auto;
}
.st-block-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}
.st-block-dot {
  width: 12px;
  height: 12px;
  flex: 0 0 12px;
  border-radius: 3px;
  border: 1px solid rgba(var(--border-rgb), 0.8);
}
.st-block-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.st-block-count {
  flex: 0 0 auto;
  color: var(--text-muted);
}
.st-stats {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px;
  border-radius: 8px;
  background: rgba(var(--surface-rgb), 0.6);
  border: 1px solid rgba(var(--border-rgb), 0.6);
}
.st-kv {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
}
.st-engine {
  display: flex;
  align-items: center;
  gap: 8px;
}
.st-engine-name {
  font-size: 13px;
  font-weight: 600;
}
.st-engine-tag {
  font-size: 10px;
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid rgba(var(--border-rgb), 0.9);
  color: var(--text-muted);
}
.st-engine-hint {
  font-size: 11px;
  line-height: 1.5;
}
</style>
