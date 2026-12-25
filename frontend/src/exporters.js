// Client-side export helpers for query / table results: CSV, Excel (.xlsx), JSON, SQL INSERT script.
// Everything is generated in the browser so exported files never touch the backend.

function pad2(n) {
  return String(n).padStart(2, '0')
}

export function fileStamp(d = new Date()) {
  return d.getFullYear() + pad2(d.getMonth() + 1) + pad2(d.getDate()) + '-' + pad2(d.getHours()) + pad2(d.getMinutes()) + pad2(d.getSeconds())
}

export function safeFileName(name, fallback = 'query-result') {
  const s = String(name || '')
    .trim()
    .replace(/[\\/:*?"<>|\r\n\t]+/g, '_')
    .replace(/^\.+|\.+$/g, '')
    .slice(0, 60)
  return s || fallback
}

export function downloadBlob(filename, blob) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 2000)
}

export function downloadText(filename, text, mime = 'text/plain;charset=utf-8') {
  downloadBlob(filename, new Blob([text], { type: mime }))
}

// ---------- CSV ----------
function csvCell(v) {
  if (v === null || v === undefined) return ''
  const s = String(v)
  return /[",\r\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s
}

export function buildCsv(columns, rows) {
  const lines = [columns.map(csvCell).join(',')]
  for (const row of rows) lines.push(row.map(csvCell).join(','))
  return '\ufeff' + lines.join('\r\n')
}

// ---------- TSV (clipboard) ----------
export function buildTsv(columns, rows, withHeader = true) {
  const cell = (v) => {
    if (v === null || v === undefined) return ''
    return String(v).replace(/\t/g, ' ').replace(/\r?\n/g, ' ')
  }
  const lines = []
  if (withHeader) lines.push(columns.map(cell).join('\t'))
  for (const row of rows) lines.push(row.map(cell).join('\t'))
  return lines.join('\n')
}

// ---------- JSON ----------
export function buildJson(columns, rows) {
  const keys = []
  const seen = {}
  for (const c of columns) {
    let k = String(c)
    if (seen[k]) {
      seen[k]++
      k = k + '_' + seen[k]
    } else {
      seen[k] = 1
    }
    keys.push(k)
  }
  const arr = rows.map((row) => {
    const o = {}
    keys.forEach((k, i) => {
      const v = row[i]
      o[k] = v === null || v === undefined ? null : v
    })
    return o
  })
  return JSON.stringify(arr, null, 2)
}

// ---------- SQL INSERT script ----------
function sqlIdent(name) {
  return '`' + String(name).replace(/`/g, '``') + '`'
}

function sqlLiteral(v) {
  if (v === null || v === undefined) return 'NULL'
  return (
    "'" +
    String(v)
      .replace(/\\/g, '\\\\')
      .replace(/'/g, "\\'")
      .replace(/\r/g, '\\r')
      .replace(/\n/g, '\\n')
      .replace(/\t/g, '\\t')
      .replace(/\u0000/g, '\\0')
      .replace(/\u001a/g, '\\Z') +
    "'"
  )
}

export function buildInsertSql(columns, rows, table = 'result_table') {
  const lines = []
  lines.push('-- 由 OpsTool 导出，共 ' + rows.length + ' 行')
  lines.push('-- 生成时间：' + new Date().toLocaleString())
  if (!rows.length) return lines.join('\n') + '\n'
  const cols = columns.map(sqlIdent).join(', ')
  const into = 'INSERT INTO ' + sqlIdent(table) + ' (' + cols + ') VALUES ('
  for (const row of rows) {
    lines.push(into + row.map(sqlLiteral).join(', ') + ');')
  }
  return lines.join('\n') + '\n'
}

export function guessTableName(sql) {
  const m = String(sql || '').match(/\bfrom\s+(?:`?[\w$]+`?\.)?`?([\w$]+)`?/i)
  return m ? m[1] : 'result_table'
}

// ---------- Excel (.xlsx, OOXML with stored zip entries) ----------
const CRC_TABLE = (() => {
  const t = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    t[n] = c >>> 0
  }
  return t
})()

function crc32(u8) {
  let c = 0xffffffff
  for (let i = 0; i < u8.length; i++) c = CRC_TABLE[(c ^ u8[i]) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}

const encoder = new TextEncoder()

function zipStored(files) {
  const now = new Date()
  const dosTime = ((now.getHours() & 0x1f) << 11) | ((now.getMinutes() & 0x3f) << 5) | ((now.getSeconds() >> 1) & 0x1f)
  const dosDate = (((now.getFullYear() - 1980) & 0x7f) << 9) | (((now.getMonth() + 1) & 0x0f) << 5) | (now.getDate() & 0x1f)
  const chunks = []
  const central = []
  let offset = 0
  for (const f of files) {
    const name = encoder.encode(f.name)
    const data = f.data
    const crc = crc32(data)
    const lh = new Uint8Array(30 + name.length)
    const dv = new DataView(lh.buffer)
    dv.setUint32(0, 0x04034b50, true)
    dv.setUint16(4, 20, true)
    dv.setUint16(6, 0x0800, true) // UTF-8 names
    dv.setUint16(8, 0, true) // stored (no compression)
    dv.setUint16(10, dosTime, true)
    dv.setUint16(12, dosDate, true)
    dv.setUint32(14, crc, true)
    dv.setUint32(18, data.length, true)
    dv.setUint32(22, data.length, true)
    dv.setUint16(26, name.length, true)
    dv.setUint16(28, 0, true)
    lh.set(name, 30)
    chunks.push(lh, data)

    const ch = new Uint8Array(46 + name.length)
    const cdv = new DataView(ch.buffer)
    cdv.setUint32(0, 0x02014b50, true)
    cdv.setUint16(4, 20, true)
    cdv.setUint16(6, 20, true)
    cdv.setUint16(8, 0x0800, true)
    cdv.setUint16(10, 0, true)
    cdv.setUint16(12, dosTime, true)
    cdv.setUint16(14, dosDate, true)
    cdv.setUint32(16, crc, true)
    cdv.setUint32(20, data.length, true)
    cdv.setUint32(24, data.length, true)
    cdv.setUint16(28, name.length, true)
    cdv.setUint16(30, 0, true)
    cdv.setUint16(32, 0, true)
    cdv.setUint16(34, 0, true)
    cdv.setUint16(36, 0, true)
    cdv.setUint32(38, 0, true)
    cdv.setUint32(42, offset, true)
    ch.set(name, 46)
    central.push(ch)
    offset += lh.length + data.length
  }
  let cdSize = 0
  for (const c of central) {
    chunks.push(c)
    cdSize += c.length
  }
  const eocd = new Uint8Array(22)
  const edv = new DataView(eocd.buffer)
  edv.setUint32(0, 0x06054b50, true)
  edv.setUint16(4, 0, true)
  edv.setUint16(6, 0, true)
  edv.setUint16(8, files.length, true)
  edv.setUint16(10, files.length, true)
  edv.setUint32(12, cdSize, true)
  edv.setUint32(16, offset, true)
  edv.setUint16(20, 0, true)
  chunks.push(eocd)
  return new Blob(chunks, { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' })
}

function xmlEsc(s) {
  return String(s)
    .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function colRef(i) {
  let s = ''
  let n = i + 1
  while (n > 0) {
    const r = (n - 1) % 26
    s = String.fromCharCode(65 + r) + s
    n = Math.floor((n - 1) / 26)
  }
  return s
}

// Keep leading zeros / long integers as text; plain decimals become real Excel numbers.
function excelNumber(v) {
  if (v === null || v === undefined) return null
  const s = String(v)
  if (!/^-?(0|[1-9]\d{0,14})(\.\d+)?$/.test(s)) return null
  const n = Number(s)
  return Number.isFinite(n) ? n : null
}

function sheetXml(columns, rows) {
  const widths = columns.map((c) => Math.min(50, Math.max(8, String(c).length * 2 + 2)))
  const MAXW = 32767
  for (const row of rows) {
    for (let i = 0; i < row.length && i < widths.length; i++) {
      const v = row[i]
      const len = v === null || v === undefined ? 0 : Math.min(MAXW, String(v).length)
      const w = Math.min(50, Math.max(8, len * 1.3 + 2))
      if (w > widths[i]) widths[i] = w
    }
  }
  const out = []
  out.push('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>')
  out.push('<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">')
  out.push('<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>')
  out.push('<sheetFormatPr defaultRowHeight="15"/>')
  out.push('<cols>' + widths.map((w, i) => `<col min="${i + 1}" max="${i + 1}" width="${Math.round(w)}" customWidth="1"/>`).join('') + '</cols>')
  out.push('<sheetData>')
  out.push(
    '<row r="1">' +
      columns.map((c, i) => `<c r="${colRef(i)}1" t="inlineStr" s="1"><is><t xml:space="preserve">${xmlEsc(c)}</t></is></c>`).join('') +
      '</row>'
  )
  for (let ri = 0; ri < rows.length; ri++) {
    const row = rows[ri]
    const cells = []
    for (let ci = 0; ci < row.length; ci++) {
      const v = row[ci]
      if (v === null || v === undefined) continue
      const ref = colRef(ci) + (ri + 2)
      const n = excelNumber(v)
      if (n !== null) {
        cells.push(`<c r="${ref}"><v>${n}</v></c>`)
      } else {
        const s = String(v)
        if (s === '') cells.push(`<c r="${ref}"/>`)
        else {
          // Excel cell text is limited to 32767 characters
          cells.push(`<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${xmlEsc(s.slice(0, MAXW))}</t></is></c>`)
        }
      }
    }
    out.push(`<row r="${ri + 2}">` + cells.join('') + '</row>')
  }
  out.push('</sheetData></worksheet>')
  return out.join('')
}

export function buildXlsx(columns, rows, sheetName = '查询结果') {
  const name = String(sheetName || '查询结果').replace(/[\\/?*[\]:]/g, '_').slice(0, 31) || 'Sheet1'
  const contentTypes =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
    '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
    '<Default Extension="xml" ContentType="application/xml"/>' +
    '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
    '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>' +
    '<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>' +
    '</Types>'
  const rootRels =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>' +
    '</Relationships>'
  const workbook =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">' +
    `<sheets><sheet name="${xmlEsc(name)}" sheetId="1" r:id="rId1"/></sheets>` +
    '</workbook>'
  const workbookRels =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>' +
    '<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>' +
    '</Relationships>'
  const styles =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">' +
    '<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>' +
    '<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>' +
    '<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>' +
    '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>' +
    '<cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs>' +
    '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>' +
    '</styleSheet>'
  const files = [
    { name: '[Content_Types].xml', data: encoder.encode(contentTypes) },
    { name: '_rels/.rels', data: encoder.encode(rootRels) },
    { name: 'xl/workbook.xml', data: encoder.encode(workbook) },
    { name: 'xl/_rels/workbook.xml.rels', data: encoder.encode(workbookRels) },
    { name: 'xl/styles.xml', data: encoder.encode(styles) },
    { name: 'xl/worksheets/sheet1.xml', data: encoder.encode(sheetXml(columns, rows)) }
  ]
  return zipStored(files)
}
