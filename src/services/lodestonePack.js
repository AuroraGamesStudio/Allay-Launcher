/**
 * Lodestone 默认资源包加载器
 *
 * 「3D 投影工坊」的渲染改由开源库 Lodestone（MIT，
 * https://github.com/mattzh72/lodestone）完成：方块模型、纹理图集、
 * 透明/自发光标记都来自它的默认资源包。
 *
 * 这里把资源包内置进代码（随构建打进 dist），不走网络请求，
 * 因此离线、内网、手机上都能用。
 */
import packAssets from '../assets/lodestone-pack/assets.json'
import atlasUrl from '../assets/lodestone-pack/atlas.png'
import opaqueTxt from '../assets/lodestone-pack/block-flags/opaque.txt?raw'
import transparentTxt from '../assets/lodestone-pack/block-flags/transparent.txt?raw'
import nonSelfCullingTxt from '../assets/lodestone-pack/block-flags/non_self_culling.txt?raw'
import emissiveJson from '../assets/lodestone-pack/block-flags/emissive.json'

let resourcesPromise = null

/**
 * 每种方块的「默认状态属性」
 *
 * 默认资源包里 grass_block 之类的方块只在 variants 里给了 `snowy=false` 这种带属性的键，
 * 不传属性时会找不到模型（表现为顶面消失）。这里从第一个 variant 里抽出属性作为默认值。
 */
const defaultProps = (() => {
  const map = Object.create(null)
  const states = (packAssets && packAssets.blockstates) || {}
  for (const id of Object.keys(states)) {
    const def = states[id]
    if (!def || !def.variants) continue
    const firstKey = Object.keys(def.variants)[0]
    if (!firstKey) continue
    const props = {}
    firstKey.split(',').forEach((part) => {
      const [k, v] = part.split('=')
      if (k && v !== undefined) props[k.trim()] = v.trim()
    })
    if (Object.keys(props).length) map[`minecraft:${id}`] = props
  }
  return map
})()

/** 取方块的默认状态属性（没有则返回 undefined） */
export function getDefaultBlockProps(blockId) {
  return defaultProps[blockId]
}


/** 从文本里抽出 minecraft:xxx 形式的方块 id（兼容两种写法） */
function parseBlockList(text) {
  const ids = new Set()
  const matches = String(text || '').match(/minecraft:[a-z0-9_]+/g) || []
  matches.forEach((m) => ids.add(m))
  String(text || '')
    .split(/\s+/)
    .map((x) => x.trim())
    .filter(Boolean)
    .forEach((token) => ids.add(token.startsWith('minecraft:') ? token : `minecraft:${token}`))
  return ids
}

/** 读取本地图片字节：优先 XHR，兼容 file://（安卓 WebView）与 alpe://（桌面） */
function loadBinary(url) {
  return new Promise((resolve, reject) => {
    try {
      const xhr = new XMLHttpRequest()
      xhr.open('GET', url, true)
      xhr.responseType = 'arraybuffer'
      xhr.onload = () => {
        if (xhr.status === 200 || xhr.status === 0) resolve(xhr.response)
        else reject(new Error(`加载纹理图集失败：HTTP ${xhr.status}`))
      }
      xhr.onerror = () => reject(new Error('加载纹理图集失败'))
      xhr.send()
    } catch (e) {
      reject(e)
    }
  })
}

async function decodeAtlas(upperPowerOfTwo) {
  const buf = await loadBinary(atlasUrl)
  const blob = new Blob([buf], { type: 'image/png' })
  const bitmap = typeof createImageBitmap === 'function' ? await createImageBitmap(blob) : null
  if (!bitmap || !bitmap.width || !bitmap.height) {
    throw new Error('无法解码纹理图集')
  }
  const size = upperPowerOfTwo(Math.max(bitmap.width, bitmap.height))
  const canvas =
    typeof OffscreenCanvas !== 'undefined'
      ? new OffscreenCanvas(size, size)
      : Object.assign(document.createElement('canvas'), { width: size, height: size })
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('无法创建 2D 画布')
  ctx.drawImage(bitmap, 0, 0)
  return { imageData: ctx.getImageData(0, 0, size, size), atlasSize: size }
}

/**
 * 加载（并缓存）Lodestone 渲染资源。
 * @returns {Promise<object>} lodestone 的 Resources 对象
 */
export function loadLodestoneResources() {
  if (resourcesPromise) return resourcesPromise
  resourcesPromise = (async () => {
    const lodestone = await import('@mattzh72/lodestone')
    const { upperPowerOfTwo } = await import('@mattzh72/lodestone/math')
    const atlas = await decodeAtlas(upperPowerOfTwo)
    const flags = {
      opaque: parseBlockList(opaqueTxt),
      transparent: parseBlockList(transparentTxt),
      nonSelfCulling: parseBlockList(nonSelfCullingTxt),
      emissive: emissiveJson
    }
    return lodestone.createResourcesFromPack({ assets: packAssets, atlas, flags })
  })()
  return resourcesPromise
}
