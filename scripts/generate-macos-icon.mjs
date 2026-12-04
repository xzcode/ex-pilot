#!/usr/bin/env node
// Platform framing only. Keep the pinned EX Brand raster byte-for-byte intact.
import { createHash } from 'node:crypto'
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawnSync } from 'node:child_process'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const sourcePath = 'assets/ex-brand/icon.png'
const svgPath = 'assets/ex-brand/macos-icon.svg'
const pngPath = 'assets/ex-brand/macos-icon.png'
const icnsPath = 'apps/desktop/src-tauri/icons/icon.icns'
const metadataPath = 'assets/ex-brand/source.json'
const expectedSource = '39ed452eb5c42b369425922e8d80c89c046ee33de0973c16cf2b4c4a9c86e983'
const cliVersion = '2.13.0'
const crop = { x: 60, y: 60, width: 264, height: 264 }
const background = '#0d2d72' // Existing artwork pixel (60, 192); only covers fractional-alpha corners.
const hash = data => createHash('sha256').update(data).digest('hex')
// Tauri emits the same image representations in nondeterministic map order.
// Canonicalize only the ICNS chunk order, preserving every encoded image byte.
const canonicalIcns = bytes => {
  if (bytes.subarray(0, 4).toString() !== 'icns' || bytes.readUInt32BE(4) !== bytes.length) {
    throw new Error('Invalid generated ICNS header')
  }
  const chunks = []
  const seen = new Set()
  for (let offset = 8; offset < bytes.length;) {
    if (offset + 8 > bytes.length) throw new Error('Truncated ICNS chunk')
    const type = bytes.subarray(offset, offset + 4).toString()
    const length = bytes.readUInt32BE(offset + 4)
    if (length < 8 || offset + length > bytes.length || seen.has(type)) throw new Error('Invalid ICNS chunk')
    seen.add(type)
    chunks.push({ type, bytes: bytes.subarray(offset, offset + length) })
    offset += length
  }
  chunks.sort((a, b) => a.type < b.type ? -1 : a.type > b.type ? 1 : 0)
  return Buffer.concat([bytes.subarray(0, 8), ...chunks.map(chunk => chunk.bytes)])
}
const check = process.argv.includes('--check')
if (process.argv.slice(2).some(arg => arg !== '--check')) throw new Error('Usage: node scripts/generate-macos-icon.mjs [--check]')

const source = readFileSync(join(root, sourcePath))
if (hash(source) !== expectedSource) throw new Error('Pinned brand source changed. Review its framing before regenerating macOS icons.')
const cli = join(root, 'apps/desktop/node_modules/@tauri-apps/cli/tauri.js')
if (!existsSync(cli)) throw new Error('Install the locked desktop tooling first: npm ci --prefix apps/desktop')
if (JSON.parse(readFileSync(join(dirname(cli), 'package.json'), 'utf8')).version !== cliVersion) {
  throw new Error(`Expected locked Tauri CLI ${cliVersion}`)
}

const svg = `<?xml version="1.0" encoding="UTF-8"?>
<!-- macOS full-bleed platform frame. Approved embedded artwork is unchanged. -->
<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="1024" height="1024" viewBox="${crop.x} ${crop.y} ${crop.width} ${crop.height}" role="img" aria-label="EX Pilot">
  <rect x="${crop.x}" y="${crop.y}" width="${crop.width}" height="${crop.height}" fill="${background}"/>
  <image x="0" y="0" width="384" height="384" xlink:href="data:image/png;base64,${source.toString('base64')}"/>
</svg>
`
const temporary = mkdtempSync(join(tmpdir(), 'ex-pilot-macos-icon-'))
try {
  const temporarySvg = join(temporary, 'macos-icon.svg')
  const output = join(temporary, 'icons')
  writeFileSync(temporarySvg, svg)
  const result = spawnSync(process.execPath, [cli, 'icon', temporarySvg, '--output', output], {
    cwd: join(root, 'apps/desktop'), encoding: 'utf8', timeout: 120_000
  })
  if (result.error || result.status !== 0) throw new Error(result.error?.message || result.stderr || 'Tauri icon export failed')
  const generated = new Map([
    [svgPath, Buffer.from(svg)],
    [pngPath, readFileSync(join(output, 'icon.png'))],
    [icnsPath, canonicalIcns(readFileSync(join(output, 'icon.icns')))]
  ])
  const metadata = JSON.parse(readFileSync(join(root, metadataPath), 'utf8'))
  metadata.files[svgPath] = { sha256: hash(generated.get(svgPath)), source: sourcePath }
  metadata.files[pngPath] = { sha256: hash(generated.get(pngPath)), source: svgPath }
  metadata.files[icnsPath] = { sha256: hash(generated.get(icnsPath)), source: svgPath }
  metadata.platform_exports = {
    ...metadata.platform_exports,
    macos: {
      source: sourcePath,
      source_sha256: expectedSource,
      canvas: [1024, 1024],
      view_box: [crop.x, crop.y, crop.width, crop.height],
      background,
      generator: `@tauri-apps/cli ${cliVersion}: tauri icon`,
      command: 'node scripts/generate-macos-icon.mjs',
      framing: 'Full-bleed opaque square; platform supplies the rounded mask. Only source canvas/edge chrome is cropped. No redraw, recoloring, or nonuniform scaling of the star and orbit.',
      quality: '264px crop of the approved raster, interpolated for larger exports; not native-HD artwork.'
    }
  }
  metadata.notes = 'Approved icon.png/master.svg and Windows/Linux exports retain their upstream bytes. The macOS ICNS is a deterministic platform-frame export; see docs/macos-icon.md. Dock rendering still requires macOS appearance acceptance.'
  generated.set(metadataPath, Buffer.from(`${JSON.stringify(metadata, null, 2)}\n`))
  for (const [relative, bytes] of generated) {
    if (check) {
      if (!existsSync(join(root, relative)) || !readFileSync(join(root, relative)).equals(bytes)) {
        throw new Error(`Generated macOS icon differs: ${relative}`)
      }
    } else {
      writeFileSync(join(root, relative), bytes)
    }
    console.log(`${check ? 'Verified' : 'Generated'} ${relative}: ${hash(bytes)}`)
  }
} finally {
  rmSync(temporary, { recursive: true, force: true })
}
