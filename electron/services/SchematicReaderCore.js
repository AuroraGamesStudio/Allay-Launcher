import { Buffer } from 'buffer'
import { ungzip, inflate as inflateZlib } from 'pako'

/**
 * SchematicReaderCore —— 投影文件解析核心（浏览器 / Node 通用）
 *
 * 支持读取并解析以下投影 / 结构文件，供「3D 投影工坊」预览：
 *   - .litematic  Litematica 投影（Regions + BlockStatePalette + BlockStates 长整型位打包）
 *   - .schematic  MCEdit 经典格式（Width/Height/Length + Blocks 数字 id + AddBlocks）
 *   - .nbt        结构方块（Structure Block）格式（size + palette + blocks）
 *   - .schem      Sponge v1/v2/v3 与 WorldEdit 格式（Palette + BlockData 变长整数）
 *
 * 解压用 pako（zlib 授权），NBT 与各格式解析为手写实现；浏览器与 Node 共用。
 */

/* ==================== NBT 标签类型 ==================== */
const NBT = {
  END: 0,
  BYTE: 1,
  SHORT: 2,
  INT: 3,
  LONG: 4,
  FLOAT: 5,
  DOUBLE: 6,
  BYTE_ARRAY: 7,
  STRING: 8,
  LIST: 9,
  COMPOUND: 10,
  INT_ARRAY: 11,
  LONG_ARRAY: 12
}

/** 传输上限：超过则抽样，避免 IPC 负载过大 */
const MAX_VOXELS = 300000
/** 侧栏方块统计条数上限 */
const TOP_BLOCKS = 40

const AIR = new Set([
  'minecraft:air',
  'minecraft:cave_air',
  'minecraft:void_air',
  'minecraft:light',
  'minecraft:barrier',
  'minecraft:structure_void',
  'air',
  'cave_air',
  'void_air',
  'light',
  'barrier',
  'structure_void'
])

function isAir(name) {
  return AIR.has(String(name || ''))
}

/* ==================== 解压 ==================== */
function inflate(input) {
  const buf = Buffer.isBuffer(input) ? input : Buffer.from(input)
  if (buf.length >= 2 && buf[0] === 0x1f && buf[1] === 0x8b) {
    try {
      return Buffer.from(ungzip(buf))
    } catch {
      return buf
    }
  }
  if (buf.length >= 2 && buf[0] === 0x78) {
    try {
      return Buffer.from(inflateZlib(buf))
    } catch {
      return buf
    }
  }
  return buf
}


/* ==================== NBT 解析 ==================== */
function readString(buf, c) {
  const len = buf.readUInt16BE(c.p)
  c.p += 2
  const s = buf.toString('utf8', c.p, c.p + len)
  c.p += len
  return s
}

function readPayload(buf, c, type) {
  switch (type) {
    case NBT.BYTE:
      return buf.readInt8(c.p++)
    case NBT.SHORT: {
      const v = buf.readInt16BE(c.p)
      c.p += 2
      return v
    }
    case NBT.INT: {
      const v = buf.readInt32BE(c.p)
      c.p += 4
      return v
    }
    case NBT.LONG: {
      const v = buf.readBigInt64BE(c.p)
      c.p += 8
      return v
    }
    case NBT.FLOAT: {
      const v = buf.readFloatBE(c.p)
      c.p += 4
      return v
    }
    case NBT.DOUBLE: {
      const v = buf.readDoubleBE(c.p)
      c.p += 8
      return v
    }
    case NBT.BYTE_ARRAY: {
      const len = buf.readInt32BE(c.p)
      c.p += 4
      const out = Buffer.from(buf.subarray(c.p, c.p + len))
      c.p += len
      return out
    }
    case NBT.STRING:
      return readString(buf, c)
    case NBT.LIST: {
      const et = buf.readUInt8(c.p)
      c.p += 1
      const len = buf.readInt32BE(c.p)
      c.p += 4
      const arr = new Array(len)
      for (let i = 0; i < len; i++) arr[i] = readPayload(buf, c, et)
      return arr
    }
    case NBT.COMPOUND: {
      const obj = {}
      for (;;) {
        const t = buf.readUInt8(c.p)
        c.p += 1
        if (t === NBT.END) break
        const nm = readString(buf, c)
        obj[nm] = readPayload(buf, c, t)
      }
      return obj
    }
    case NBT.INT_ARRAY: {
      const len = buf.readInt32BE(c.p)
      c.p += 4
      const arr = new Array(len)
      for (let i = 0; i < len; i++) {
        arr[i] = buf.readInt32BE(c.p)
        c.p += 4
      }
      return arr
    }
    case NBT.LONG_ARRAY: {
      const len = buf.readInt32BE(c.p)
      c.p += 4
      const arr = new Array(len)
      for (let i = 0; i < len; i++) {
        arr[i] = buf.readBigInt64BE(c.p)
        c.p += 8
      }
      return arr
    }
    default:
      throw new Error('nbt-unknown-tag-' + type)
  }
}

/** 解析根复合标签；自动识别 gzip / zlib / 未压缩 */
function readNBT(input) {
  const buf = inflate(input)
  const c = { p: 0 }
  const type = buf.readUInt8(c.p)
  c.p += 1
  if (type === NBT.END) return {}
  readString(buf, c)
  return readPayload(buf, c, type)
}

/* ==================== 变长整数（Sponge BlockData） ==================== */
function readVarint(buf, c) {
  let value = 0
  let shift = 0
  for (;;) {
    if (c.p >= buf.length) break
    const b = buf[c.p++]
    value |= (b & 0x7f) << shift
    if ((b & 0x80) === 0) break
    shift += 7
  }
  return value >>> 0
}

/* ==================== 数字 id -> 方块名（MCEdit .schematic） ==================== */
const LEGACY = [
  'air', 'stone', 'grass_block', 'dirt', 'cobblestone', 'oak_planks', 'oak_sapling',
  'bedrock', 'water', 'water', 'lava', 'lava', 'sand', 'gravel', 'gold_ore', 'iron_ore',
  'coal_ore', 'oak_log', 'oak_leaves', 'sponge', 'glass', 'lapis_ore', 'lapis_block',
  'dispenser', 'sandstone', 'note_block', 'red_bed', 'powered_rail', 'detector_rail',
  'sticky_piston', 'cobweb', 'grass', 'dead_bush', 'piston', 'piston_head', 'white_wool',
  'piston_head', 'dandelion', 'poppy', 'brown_mushroom', 'red_mushroom', 'gold_block',
  'iron_block', 'stone_slab', 'stone_slab', 'bricks', 'tnt', 'bookshelf',
  'mossy_cobblestone', 'obsidian', 'torch', 'fire', 'spawner', 'oak_stairs', 'chest',
  'redstone_wire', 'diamond_ore', 'diamond_block', 'crafting_table', 'wheat', 'farmland',
  'furnace', 'furnace', 'oak_sign', 'oak_door', 'ladder', 'rail', 'stone_stairs',
  'oak_wall_sign', 'lever', 'stone_pressure_plate', 'iron_door', 'oak_pressure_plate',
  'redstone_ore', 'redstone_ore', 'redstone_torch', 'redstone_torch', 'stone_button',
  'snow', 'ice', 'snow_block', 'cactus', 'sugar_cane', 'jukebox', 'oak_fence', 'pumpkin',
  'netherrack', 'soul_sand', 'glowstone', 'nether_portal', 'jack_o_lantern', 'cake',
  'repeater', 'repeater', 'white_stained_glass', 'oak_trapdoor', 'infested_stone',
  'stone_bricks', 'brown_mushroom_block', 'red_mushroom_block', 'iron_bars', 'glass_pane',
  'melon', 'pumpkin_stem', 'melon_stem', 'vine', 'oak_fence_gate', 'brick_stairs',
  'stone_brick_stairs', 'mycelium', 'lily_pad', 'nether_bricks', 'nether_brick_fence',
  'nether_brick_stairs', 'nether_wart', 'enchanting_table', 'brewing_stand', 'cauldron',
  'end_portal', 'end_portal_frame', 'end_stone', 'dragon_egg', 'redstone_lamp',
  'redstone_lamp', 'oak_slab', 'oak_slab', 'cocoa', 'sandstone_stairs', 'emerald_ore',
  'ender_chest', 'tripwire_hook', 'tripwire', 'emerald_block', 'spruce_stairs',
  'birch_stairs', 'jungle_stairs', 'command_block', 'beacon', 'cobblestone_wall',
  'flower_pot', 'carrots', 'potatoes', 'oak_button', 'skeleton_skull', 'anvil',
  'trapped_chest', 'light_weighted_pressure_plate', 'heavy_weighted_pressure_plate',
  'comparator', 'comparator', 'daylight_detector', 'redstone_block', 'nether_quartz_ore',
  'hopper', 'quartz_block', 'quartz_stairs', 'activator_rail', 'dropper',
  'white_terracotta', 'white_stained_glass_pane', 'oak_leaves', 'oak_log',
  'acacia_stairs', 'dark_oak_stairs', 'slime_block', 'barrier', 'iron_trapdoor',
  'prismarine', 'sea_lantern', 'hay_block', 'white_carpet', 'terracotta', 'coal_block',
  'packed_ice', 'sunflower', 'white_banner', 'white_banner', 'daylight_detector',
  'red_sandstone', 'red_sandstone_stairs', 'red_sandstone_slab', 'red_sandstone_slab',
  'spruce_fence_gate', 'birch_fence_gate', 'jungle_fence_gate', 'dark_oak_fence_gate',
  'acacia_fence_gate', 'spruce_fence', 'birch_fence', 'jungle_fence', 'dark_oak_fence',
  'acacia_fence', 'spruce_door', 'birch_door', 'jungle_door', 'acacia_door', 'dark_oak_door',
  'end_rod', 'chorus_plant', 'chorus_flower', 'purpur_block', 'purpur_pillar',
  'purpur_stairs', 'purpur_slab', 'purpur_slab', 'end_stone_bricks', 'beetroots',
  'dirt_path', 'end_gateway', 'repeating_command_block', 'chain_command_block',
  'frosted_ice', 'magma_block', 'nether_wart_block', 'red_nether_bricks', 'bone_block',
  'structure_void', 'observer', 'white_shulker_box', 'orange_shulker_box',
  'magenta_shulker_box', 'light_blue_shulker_box', 'yellow_shulker_box', 'lime_shulker_box',
  'pink_shulker_box', 'gray_shulker_box', 'light_gray_shulker_box', 'cyan_shulker_box',
  'purple_shulker_box', 'blue_shulker_box', 'brown_shulker_box', 'green_shulker_box',
  'red_shulker_box', 'black_shulker_box', 'white_glazed_terracotta',
  'orange_glazed_terracotta', 'magenta_glazed_terracotta', 'light_blue_glazed_terracotta',
  'yellow_glazed_terracotta', 'lime_glazed_terracotta', 'pink_glazed_terracotta',
  'gray_glazed_terracotta', 'light_gray_glazed_terracotta', 'cyan_glazed_terracotta',
  'purple_glazed_terracotta', 'blue_glazed_terracotta', 'brown_glazed_terracotta',
  'green_glazed_terracotta', 'red_glazed_terracotta', 'black_glazed_terracotta',
  'white_concrete', 'white_concrete_powder'
]

function legacyName(id) {
  const n = LEGACY[id]
  return 'minecraft:' + (n || 'stone')
}

/* ==================== 方块名 -> 近似颜色 ==================== */
const DYE = {
  white: '#cfd5d6',
  orange: '#f07613',
  magenta: '#bd44b3',
  light_blue: '#3ab3da',
  yellow: '#f8c627',
  lime: '#5ea818',
  pink: '#ed8dac',
  gray: '#3e4447',
  light_gray: '#8e8e86',
  cyan: '#158991',
  purple: '#64209c',
  blue: '#2c2e8f',
  brown: '#6b4a2b',
  green: '#3b5b1e',
  red: '#8e2121',
  black: '#080a0f'
}

const WOOD = {
  oak: '#b8945f',
  spruce: '#7a5a32',
  birch: '#d7cb8d',
  jungle: '#b6875b',
  acacia: '#ba6337',
  dark_oak: '#4b3018',
  mangrove: '#773932',
  cherry: '#e3b6b4',
  bamboo: '#c6b34d',
  crimson: '#7c3a56',
  warped: '#398382',
  pale_oak: '#e0d3b3'
}

const LEAF = {
  oak: '#3f7a2e',
  spruce: '#2f5a35',
  birch: '#6d9a4a',
  jungle: '#2f7a2a',
  acacia: '#5c8a34',
  dark_oak: '#2f5a26',
  mangrove: '#3d7a3a',
  cherry: '#e8a8c8',
  azalea: '#4a7a34',
  flower: '#4a7a34',
  pale_oak: '#6f8a55'
}

const EXACT = {
  stone: '#7d7d7d',
  cobblestone: '#7a7a7a',
  mossy_cobblestone: '#6a7a5c',
  smooth_stone: '#9a9a9a',
  stone_bricks: '#7a7a7a',
  mossy_stone_bricks: '#6a7a5c',
  bricks: '#985542',
  dirt: '#79553a',
  coarse_dirt: '#77553b',
  rooted_dirt: '#77553b',
  grass_block: '#5d9b3f',
  grass: '#5d9b3f',
  podzol: '#5b3d1e',
  mycelium: '#6f6265',
  farmland: '#6b4a2a',
  dirt_path: '#967a4d',
  sand: '#dbd3a0',
  red_sand: '#bf6c2d',
  sandstone: '#d8d0a4',
  red_sandstone: '#bf6c2d',
  gravel: '#7f7d7c',
  clay: '#a4a8b8',
  bedrock: '#565656',
  obsidian: '#14121d',
  crying_obsidian: '#26165c',
  netherrack: '#6f3634',
  soul_sand: '#524134',
  soul_soil: '#4a3a2c',
  end_stone: '#dbde9e',
  end_stone_bricks: '#d0d39a',
  purpur_block: '#a877a8',
  purpur_pillar: '#b98bc0',
  glowstone: '#f9d67a',
  sea_lantern: '#cfe6e0',
  shroomlight: '#f0923a',
  ochre_froglight: '#e8e0a8',
  verdant_froglight: '#c8e0b0',
  pearlescent_froglight: '#e8d0e0',
  water: '#3f5fd8',
  lava: '#d45b12',
  ice: '#7ab0e8',
  packed_ice: '#8ab6e8',
  blue_ice: '#74a4e8',
  frosted_ice: '#a8d0f0',
  snow_block: '#f2fbfb',
  snow: '#f2fbfb',
  powder_snow: '#f4fcfc',
  coal_block: '#101010',
  iron_block: '#d8d8d8',
  gold_block: '#f9ec4e',
  diamond_block: '#5decd5',
  emerald_block: '#3edb6a',
  lapis_block: '#1e4a9c',
  redstone_block: '#a81a06',
  netherite_block: '#42383a',
  quartz_block: '#e8e2d8',
  smooth_quartz: '#e8e2d8',
  amethyst_block: '#8561bf',
  copper_block: '#c07252',
  exposed_copper: '#a0836f',
  weathered_copper: '#6a9b72',
  oxidized_copper: '#4f9a77',
  glass: '#b8d6e8',
  tinted_glass: '#2a2a2e',
  iron_bars: '#8a8a8a',
  hay_block: '#c2a51f',
  melon: '#8ea032',
  pumpkin: '#c07615',
  carved_pumpkin: '#c07615',
  jack_o_lantern: '#e0a02a',
  crafting_table: '#8a6b3f',
  furnace: '#6a6a6a',
  chest: '#8a6a3a',
  barrel: '#8a6a3a',
  bookshelf: '#9a7d52',
  sponge: '#c3c34c',
  tnt: '#c03a2a',
  slime_block: '#6fbf5a',
  honey_block: '#e8a72a',
  target: '#c9b08a',
  cobweb: '#e0e8e8',
  vine: '#3f7a2e',
  lily_pad: '#2f6a2a',
  cactus: '#4f7a34',
  bamboo: '#a8b83a',
  mud: '#4a3a3c',
  packed_mud: '#8a6a52',
  mud_bricks: '#8a6a52',
  deepslate: '#4a4a4a',
  cobbled_deepslate: '#4f4f4f',
  polished_deepslate: '#4a4a52',
  deepslate_bricks: '#464646',
  deepslate_tiles: '#3c3c3c',
  tuff: '#6b6b63',
  calcite: '#dfe0da',
  dripstone_block: '#8a6a56',
  pointed_dripstone: '#8a6a56',
  basalt: '#4c4c50',
  polished_basalt: '#585860',
  blackstone: '#2b252b',
  polished_blackstone: '#332d33',
  gilded_blackstone: '#3a2f24',
  prismarine: '#5f9e93',
  dark_prismarine: '#33584f',
  prismarine_bricks: '#63a79a',
  sculk: '#0f1a22',
  sculk_catalyst: '#12202a',
  bone_block: '#d8d0b0',
  nether_wart_block: '#7a1c1c',
  warped_wart_block: '#2a6a68',
  nether_bricks: '#2c1519',
  red_nether_bricks: '#450a0c',
  magma_block: '#8e3a12',
  nether_quartz_ore: '#7a5a52',
  glow_lichen: '#7a8f6a',
  moss_block: '#5a7a3a',
  moss_carpet: '#5a7a3a',
  honeycomb_block: '#d88a2a',
  note_block: '#6a5236',
  jukebox: '#6a5236',
  ladder: '#8a6a3a',
  scaffolding: '#b8945f',
  torch: '#e8c86a',
  lantern: '#8a7a5a',
  sea_pickle: '#5a7a4a',
  conduit: '#5a7a7a',
  beacon: '#7ad0d8',
  spawner: '#2a3a44',
  barrier: '#c03030',
  structure_void: '#8a8a8a',
  light: '#f0e8b0',
  flower_pot: '#8a4a3a',
  end_rod: '#e8e0d0',
  dragon_egg: '#1a0e22',
  end_portal_frame: '#2a4a44',
  obsidian_pillar: '#14121d'
}

function hexToRgb(hex) {
  let h = String(hex || '').replace('#', '').trim()
  if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2]
  const n = parseInt(h, 16)
  if (Number.isNaN(n)) return [138, 143, 152]
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255]
}

function rgbToHex(rgb) {
  const c = (v) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, '0')
  return '#' + c(rgb[0]) + c(rgb[1]) + c(rgb[2])
}

function lighten(hex, amount) {
  const [r, g, b] = hexToRgb(hex)
  return rgbToHex([r + (255 - r) * amount, g + (255 - g) * amount, b + (255 - b) * amount])
}

function darken(hex, factor) {
  const [r, g, b] = hexToRgb(hex)
  return rgbToHex([r * factor, g * factor, b * factor])
}

function mix(a, b, t) {
  const [r1, g1, b1] = hexToRgb(a)
  const [r2, g2, b2] = hexToRgb(b)
  return rgbToHex([r1 + (r2 - r1) * t, g1 + (g2 - g1) * t, b1 + (b2 - b1) * t])
}

/** 兜底色：由方块名稳定散列到柔和色相 */
function hashColor(name) {
  let h = 0
  for (let i = 0; i < name.length; i++) h = (h * 31 + name.charCodeAt(i)) >>> 0
  const hue = h % 360
  const sat = 0.18 + ((h >> 9) % 18) / 100
  const light = 0.42 + ((h >> 17) % 22) / 100
  // HSL -> RGB
  const c = (1 - Math.abs(2 * light - 1)) * sat
  const x = c * (1 - Math.abs(((hue / 60) % 2) - 1))
  const m = light - c / 2
  let rgb
  if (hue < 60) rgb = [c, x, 0]
  else if (hue < 120) rgb = [x, c, 0]
  else if (hue < 180) rgb = [0, c, x]
  else if (hue < 240) rgb = [0, x, c]
  else if (hue < 300) rgb = [x, 0, c]
  else rgb = [c, 0, x]
  return rgbToHex([(rgb[0] + m) * 255, (rgb[1] + m) * 255, (rgb[2] + m) * 255])
}

/** 方块名 -> 近似颜色（用于无贴图环境下的体素预览着色） */
export function blockColor(rawName) {
  const name = String(rawName || '').replace(/^minecraft:/, '')
  if (!name) return '#8a8f98'
  if (EXACT[name]) return EXACT[name]

  // 混凝土 / 羊毛 / 陶瓦 / 染色玻璃 / 地毯 / 床 / 旗帜 / 潜影盒 / 蜡烛
  const dyed = name.match(
    /^([a-z_]+)_(concrete|concrete_powder|wool|carpet|terracotta|glazed_terracotta|stained_glass|stained_glass_pane|bed|banner|shulker_box|candle)$/
  )
  if (dyed && DYE[dyed[1]]) {
    const base = DYE[dyed[1]]
    switch (dyed[2]) {
      case 'concrete':
        return base
      case 'concrete_powder':
        return lighten(base, 0.14)
      case 'wool':
      case 'carpet':
        return lighten(base, 0.2)
      case 'terracotta':
        return mix(base, '#9a6b4a', 0.55)
      case 'glazed_terracotta':
        return mix(base, '#b08060', 0.42)
      case 'stained_glass':
      case 'stained_glass_pane':
        return mix(base, '#cfe0ee', 0.38)
      default:
        return base
    }
  }

  // 木板 / 原木 / 树叶 / 门 / 栅栏等木质方块
  const wood = name.match(
    /^([a-z_]+)_(planks|log|wood|hyphae|leaves|sapling|sign|door|trapdoor|fence|fence_gate|slab|stairs|button|pressure_plate|boat|hanging_sign)$/
  )
  if (wood && WOOD[wood[1]]) {
    const base = WOOD[wood[1]]
    const kind = wood[2]
    if (kind === 'log' || kind === 'wood' || kind === 'hyphae') return darken(base, 0.76)
    if (kind === 'leaves') return LEAF[wood[1]] || darken(base, 0.68)
    if (kind === 'sapling') return LEAF[wood[1]] || darken(base, 0.8)
    if (kind === 'door' || kind === 'trapdoor') return darken(base, 0.92)
    return base
  }

  // 矿石
  if (/_ore$/.test(name)) {
    const mineral = name.replace(/_ore$/, '')
    const MINERAL = {
      coal: '#2b2b2b',
      iron: '#d8af93',
      copper: '#c07252',
      gold: '#f9ec4e',
      diamond: '#5decd5',
      emerald: '#3edb6a',
      lapis: '#1e4a9c',
      redstone: '#a81a06',
      quartz: '#e8e2d8',
      nether_gold: '#f9ec4e',
      ancient_debris: '#5a4038',
      deepslate: '#4a4a4a'
    }
    let base = '#7d7d7d'
    if (/deepslate/.test(name)) base = '#4a4a4a'
    else if (/^nether_/.test(name)) base = '#6f3634'
    else if (/blackstone/.test(name)) base = '#2b252b'
    return mix(base, MINERAL[mineral] || '#c9c9c9', 0.5)
  }

  // 关键词兜底
  if (name.includes('deepslate')) return '#4a4a4a'
  if (name.includes('blackstone')) return '#2b252b'
  if (name.includes('basalt')) return '#4c4c50'
  if (name.includes('calcite')) return '#dfe0da'
  if (name.includes('tuff')) return '#6b6b63'
  if (name.includes('dripstone')) return '#8a6a56'
  if (name.includes('mud')) return '#4a3a3c'
  if (name.includes('prismarine')) return '#5f9e93'
  if (name.includes('sculk')) return '#0f1a22'
  if (name.includes('moss')) return '#5a7a3a'
  if (name.includes('vine') || name.includes('kelp') || name.includes('seagrass')) return '#3f7a2e'
  if (name.includes('coral')) return '#d8586f'
  if (name.includes('copper')) return '#c07252'
  if (name.includes('quartz')) return '#e8e2d8'
  if (name.includes('brick')) return '#985542'
  if (name.includes('glass')) return '#b8d6e8'
  if (name.includes('ice')) return '#8ab6e8'
  if (name.includes('sand')) return '#dbd3a0'
  if (name.includes('leaves')) return '#3f7a2e'
  if (name.includes('planks')) return '#b8945f'
  if (name.includes('log')) return '#6a4a2a'
  if (name.includes('stone')) return '#7d7d7d'
  if (name.includes('dirt')) return '#79553a'
  if (name.includes('wool')) return '#cfd5d6'
  if (name.includes('concrete')) return '#8a8f98'
  if (name.includes('terracotta')) return '#96604a'
  if (name.includes('slab') || name.includes('stairs') || name.includes('wall')) return '#7d7d7d'

  return hashColor(name)
}

/* ==================== 各格式解析（输出统一的全局坐标体素） ==================== */
function idxFactory() {
  const map = new Map()
  const names = []
  return {
    names,
    idxOf(name) {
      let i = map.get(name)
      if (i == null) {
        i = names.length
        map.set(name, i)
        names.push(name)
      }
      return i
    }
  }
}

/** 读取 NBT 三维向量：兼容 {x,y,z} 复合标签与 [x,y,z] 数组两种写法 */
function readVec3(value) {
  if (Array.isArray(value)) {
    return [value[0] | 0, value[1] | 0, value[2] | 0]
  }
  if (value && typeof value === 'object') {
    return [value.x | 0, value.y | 0, value.z | 0]
  }
  return [0, 0, 0]
}

/** Litematica .litematic */
function parseLitematic(root) {
  const regions = root.Regions && typeof root.Regions === 'object' ? root.Regions : {}
  const keys = Object.keys(regions)
  if (!keys.length) return null

  const pal = idxFactory()
  const voxels = []

  for (const key of keys) {
    const region = regions[key]
    if (!region || typeof region !== 'object') continue
    // Litematica 的 Position / Size 是 {x,y,z} 复合标签（不是数组）
    const pos = readVec3(region.Position)
    const size = readVec3(region.Size)
    const sx = Math.abs(size[0])
    const sy = Math.abs(size[1])
    const sz = Math.abs(size[2])
    if (!sx || !sy || !sz) continue
    const ox = size[0] < 0 ? pos[0] + size[0] + 1 : pos[0]
    const oy = size[1] < 0 ? pos[1] + size[1] + 1 : pos[1]
    const oz = size[2] < 0 ? pos[2] + size[2] + 1 : pos[2]
    const statePalette = Array.isArray(region.BlockStatePalette) ? region.BlockStatePalette : []
    const longs = Array.isArray(region.BlockStates) ? region.BlockStates : []
    if (!longs.length || !statePalette.length) continue

    const bits = Math.max(2, Math.ceil(Math.log2(Math.max(1, statePalette.length))))
    const mask = (1n << BigInt(bits)) - 1n
    const count = sx * sy * sz
    const plane = sx * sz

    for (let i = 0; i < count; i++) {
      const start = BigInt(i * bits)
      const li = Number(start >> 6n)
      const off = Number(start & 63n)
      if (li >= longs.length) break
      let v = (longs[li] >> BigInt(off)) & mask
      if (off + bits > 64 && li + 1 < longs.length) {
        v |= (longs[li + 1] << BigInt(64 - off)) & mask
      }
      const entry = statePalette[Number(v)]
      const name = entry && entry.Name ? String(entry.Name) : ''
      if (!name || isAir(name)) continue
      const x = i % sx
      const z = Math.floor(i / sx) % sz
      const y = Math.floor(i / plane)
      voxels.push(ox + x, oy + y, oz + z, pal.idxOf(name))
    }
  }

  return { voxels, palette: pal.names, format: 'litematic' }
}

/** 结构方块 .nbt */
function parseStructure(root) {
  const sizeRaw = root.size
  let sx = 0
  let sy = 0
  let sz = 0
  if (Array.isArray(sizeRaw)) {
    sx = sizeRaw[0] | 0
    sy = sizeRaw[1] | 0
    sz = sizeRaw[2] | 0
  } else if (sizeRaw && typeof sizeRaw === 'object') {
    sx = (sizeRaw.x | 0) || 0
    sy = (sizeRaw.y | 0) || 0
    sz = (sizeRaw.z | 0) || 0
  }
  const rawPalette = Array.isArray(root.palette) ? root.palette : []
  const blocks = Array.isArray(root.blocks) ? root.blocks : []
  if (!rawPalette.length || !blocks.length) return null

  const stateName = new Map()
  rawPalette.forEach((p, i) => {
    stateName.set(i, p && p.Name ? String(p.Name) : 'minecraft:air')
  })

  const pal = idxFactory()
  const voxels = []
  for (const b of blocks) {
    if (!b || typeof b !== 'object') continue
    const state = Number(b.state) || 0
    const name = stateName.get(state)
    if (!name || isAir(name)) continue
    const pos = Array.isArray(b.pos) ? b.pos : [0, 0, 0]
    voxels.push(pos[0] | 0, pos[1] | 0, pos[2] | 0, pal.idxOf(name))
  }
  return { voxels, palette: pal.names, format: 'nbt', size: [sx, sy, sz] }
}

/** MCEdit .schematic */
function parseMcedit(root) {
  const sx = Number(root.Width) || 0
  const sy = Number(root.Height) || 0
  const sz = Number(root.Length) || 0
  const blocks = root.Blocks
  if (!sx || !sy || !sz || !Buffer.isBuffer(blocks)) return null

  const add = Buffer.isBuffer(root.AddBlocks) ? root.AddBlocks : null
  const pal = idxFactory()
  const voxels = []
  const total = Math.min(blocks.length, sx * sy * sz)

  for (let i = 0; i < total; i++) {
    let id = blocks[i] & 0xff
    if (add) {
      const nib = (add[i >> 1] >> ((i & 1) * 4)) & 0x0f
      id |= nib << 8
    }
    if (id === 0) continue
    const name = legacyName(id)
    if (isAir(name)) continue
    const x = i % sx
    const z = Math.floor(i / sx) % sz
    const y = Math.floor(i / (sx * sz))
    voxels.push(x, y, z, pal.idxOf(name))
  }
  return { voxels, palette: pal.names, format: 'schematic', size: [sx, sy, sz] }
}

/** Sponge v1 / v2 / v3 与 WorldEdit .schem */
function parseSponge(root) {
  let container = root
  if (root.Schematic && typeof root.Schematic === 'object') container = root.Schematic
  if (container.Blocks && typeof container.Blocks === 'object' && !Buffer.isBuffer(container.Blocks)) {
    container = { ...container, ...container.Blocks }
  }

  const sx = Number(container.Width) || 0
  const sy = Number(container.Height) || 0
  const sz = Number(container.Length) || 0
  const data = container.BlockData
  if (!sx || !sy || !sz || !Buffer.isBuffer(data)) return null

  // 建立 id -> 方块名映射（Palette 既可能是复合标签，也可能是字符串列表）
  const idToName = new Map()
  const paletteRaw = container.Palette
  if (Array.isArray(paletteRaw)) {
    paletteRaw.forEach((n, i) => idToName.set(i, String(n)))
  } else if (paletteRaw && typeof paletteRaw === 'object') {
    for (const [n, id] of Object.entries(paletteRaw)) idToName.set(Number(id) | 0, n)
  }
  if (!idToName.size) return null

  const pal = idxFactory()
  const voxels = []
  const total = sx * sy * sz
  const c = { p: 0 }
  const isV3 = Number(container.Version) >= 3

  if (isV3) {
    // v3：BlockData 为变长整数，顺序为 y,z,x
    for (let i = 0; i < total && c.p < data.length; i++) {
      const id = readVarint(data, c)
      const name = idToName.get(id)
      if (!name || isAir(name)) continue
      const x = i % sx
      const z = Math.floor(i / sx) % sz
      const y = Math.floor(i / (sx * sz))
      voxels.push(x, y, z, pal.idxOf(name))
    }
  } else {
    // v1 / v2：每个方块一个字节（PaletteMax 小于 256）
    for (let i = 0; i < total && i < data.length; i++) {
      const id = data[i] & 0xff
      const name = idToName.get(id)
      if (!name || isAir(name)) continue
      const x = i % sx
      const z = Math.floor(i / sx) % sz
      const y = Math.floor(i / (sx * sz))
      voxels.push(x, y, z, pal.idxOf(name))
    }
  }
  return { voxels, palette: pal.names, format: 'schem', size: [sx, sy, sz] }
}

/* ==================== 统一装配 ==================== */
function assemble(parsed, meta) {
  const raw = parsed && Array.isArray(parsed.voxels) ? parsed.voxels : []
  if (!raw.length) {
    return { success: false, error: 'empty', message: '文件中没有可预览的方块' }
  }

  let minX = Infinity
  let minY = Infinity
  let minZ = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  let maxZ = -Infinity
  for (let i = 0; i < raw.length; i += 4) {
    const x = raw[i]
    const y = raw[i + 1]
    const z = raw[i + 2]
    if (x < minX) minX = x
    if (y < minY) minY = y
    if (z < minZ) minZ = z
    if (x > maxX) maxX = x
    if (y > maxY) maxY = y
    if (z > maxZ) maxZ = z
  }

  const sizeX = maxX - minX + 1
  const sizeY = maxY - minY + 1
  const sizeZ = maxZ - minZ + 1
  const total = sizeX * sizeY * sizeZ
  const nonAir = raw.length / 4

  // 归一化到原点
  let flat = raw
  if (minX || minY || minZ) {
    flat = new Array(raw.length)
    for (let i = 0; i < raw.length; i += 4) {
      flat[i] = raw[i] - minX
      flat[i + 1] = raw[i + 1] - minY
      flat[i + 2] = raw[i + 2] - minZ
      flat[i + 3] = raw[i + 3]
    }
  }

  // 超限抽样
  let truncated = false
  if (nonAir > MAX_VOXELS) {
    truncated = true
    const stride = Math.ceil(nonAir / MAX_VOXELS)
    const out = []
    for (let q = 0; q < nonAir; q += stride) {
      const i = q * 4
      out.push(flat[i], flat[i + 1], flat[i + 2], flat[i + 3])
    }
    flat = out
  }

  const paletteNames = parsed.palette || []
  const palette = paletteNames.map((block) => ({ block, color: blockColor(block) }))

  // 方块统计（按数量倒序）
  const counts = new Array(paletteNames.length).fill(0)
  for (let i = 3; i < flat.length; i += 4) {
    const idx = flat[i]
    if (idx >= 0 && idx < counts.length) counts[idx]++
  }
  const blocks = counts
    .map((count, idx) => ({ block: paletteNames[idx] || 'minecraft:stone', color: palette[idx]?.color || '#8a8f98', count }))
    .filter((b) => b.count > 0)
    .sort((a, b) => b.count - a.count)
    .slice(0, TOP_BLOCKS)

  return {
    success: true,
    name: meta.name,
    file: meta.file,
    format: meta.format,
    sizeX,
    sizeY,
    sizeZ,
    total,
    nonAir,
    shown: flat.length / 4,
    truncated,
    palette,
    blocks,
    voxels: flat
  }
}

/* ==================== 对外接口 ==================== */
const FORMAT_BY_EXT = {
  '.litematic': 'litematic',
  '.schematic': 'schematic',
  '.schem': 'schem',
  '.nbt': 'nbt',
  '.snbt': 'nbt'
}

/**
 * 解析投影文件缓冲区
 * @param {Buffer} buffer 文件内容
 * @param {string} [ext]  扩展名（含点，小写）
 * @param {string} [name] 文件名
 */
export function readProjectionBuffer(buffer, ext = '', name = '') {
  let root
  try {
    root = readNBT(buffer)
  } catch (e) {
    return { success: false, error: 'parse-failed', message: '无法解析该文件，可能不是有效的投影文件' }
  }
  if (!root || typeof root !== 'object') {
    return { success: false, error: 'parse-failed', message: '无法解析该文件，可能不是有效的投影文件' }
  }

  let parsed = null
  if (root.Regions && typeof root.Regions === 'object') {
    parsed = parseLitematic(root)
  }
  if (!parsed && Buffer.isBuffer(root.Blocks) && root.Width) {
    parsed = parseMcedit(root)
  }
  if (!parsed && (root.Schematic || root.BlockData || (root.Blocks && root.Blocks.Palette))) {
    parsed = parseSponge(root)
  }
  if (!parsed && Array.isArray(root.palette) && Array.isArray(root.blocks)) {
    parsed = parseStructure(root)
  }

  if (!parsed) {
    return {
      success: false,
      error: 'unsupported',
      message: '暂不支持该投影格式，请使用 .litematic / .schematic / .nbt / .schem'
    }
  }

  const format = FORMAT_BY_EXT[String(ext).toLowerCase()] || parsed.format || 'unknown'
  return assemble(parsed, { name: String(name || ''), file: String(name || ''), format })
}


export default { readProjectionBuffer, blockColor }
