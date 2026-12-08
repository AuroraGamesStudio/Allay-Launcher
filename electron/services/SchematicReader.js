import fs from 'fs/promises'
import path from 'path'
import { readProjectionBuffer, blockColor } from './SchematicReaderCore.js'

/**
 * SchematicReader —— 投影文件读取器（Node 侧）
 *
 * 解析逻辑放在 SchematicReaderCore.js：它不依赖 fs / zlib，
 * 浏览器（安卓 WebView）与 Electron 主进程共用同一份代码，
 * 保证两端解析结果完全一致。
 */

/**
 * 读取并解析投影文件
 * @param {string} filePath 投影文件绝对路径
 */
export async function readProjectionFile(filePath) {
  const p = String(filePath || '')
  if (!p) return { success: false, error: 'no-file', message: '未指定文件' }
  let buffer
  try {
    const stat = await fs.stat(p)
    if (!stat.isFile()) return { success: false, error: 'not-file', message: '目标不是文件' }
    if (stat.size > 200 * 1024 * 1024) {
      return { success: false, error: 'too-big', message: '文件过大（超过 200MB），无法预览' }
    }
    buffer = await fs.readFile(p)
  } catch (e) {
    return { success: false, error: 'read-failed', message: '读取文件失败：' + (e && e.message ? e.message : '') }
  }
  return readProjectionBuffer(buffer, path.extname(p), path.basename(p))
}

export { readProjectionBuffer, blockColor }
export default { readProjectionFile, readProjectionBuffer, blockColor }
