// Shared SQL / DDL syntax highlighter used by the query editor, DDL viewer and table SQL preview.
const KEYWORDS = new Set((
  'CREATE TABLE ALTER DROP TRUNCATE RENAME ADD COLUMN MODIFY CHANGE INDEX KEY PRIMARY UNIQUE FULLTEXT SPATIAL FOREIGN REFERENCES CONSTRAINT CHECK USING BTREE HASH ' +
  'IF EXISTS NOT NULL DEFAULT AUTO_INCREMENT UNSIGNED ZEROFILL CHARACTER SET CHARSET COLLATE ENGINE ROW_FORMAT COMMENT ON DELETE UPDATE CASCADE RESTRICT NO ACTION ' +
  'DATABASE SCHEMA VIEW TRIGGER PROCEDURE FUNCTION EVENT TEMPORARY REPLACE INTO VALUES SELECT FROM WHERE INSERT JOIN LEFT RIGHT INNER OUTER CROSS GROUP ORDER BY LIMIT OFFSET DESC ASC ' +
  'HAVING DISTINCT UNION ALL AS AND OR IN IS BETWEEN LIKE CASE WHEN THEN ELSE END GENERATED ALWAYS STORED VIRTUAL PERSISTENT STATS STORAGE DISK MEMORY FORMAT FIXED DYNAMIC COMPRESSED REDUNDANT COMPACT ' +
  'DEFINER SECURITY INVOKER SQL DATA BEFORE AFTER EACH ROW NEW OLD BEGIN CALL RETURN DECLARE IF LOOP WHILE DO THEN ELSEIF END IF PARTITION RANGE LIST COLUMNS LINEAR ALGORITHM LOCK NONE SHARED EXCLUSIVE ' +
  'GRANT REVOKE PRIVILEGES TO WITH OPTION SHOW DATABASES TABLES DESCRIBE EXPLAIN ANALYZE VACUUM OPTIMIZE REPAIR FLUSH KILL START STOP TRANSACTION COMMIT ROLLBACK SAVEPOINT XA ' +
  'CURRENT_TIMESTAMP CURRENT_DATE CURRENT_TIME NOW LOCALTIME LOCALTIMESTAMP TRUE FALSE UNKNOWN ESCAPE REGEXP RLIKE DIV MOD XOR BINARY COLLATE CONVERT CAST'
).split(/\s+/).filter(Boolean))

const TYPES = new Set((
  'TINYINT SMALLINT MEDIUMINT INT INTEGER BIGINT DECIMAL NUMERIC FLOAT DOUBLE REAL BIT BOOL BOOLEAN ' +
  'DATE DATETIME TIMESTAMP TIME YEAR ' +
  'CHAR VARCHAR TINYTEXT TEXT MEDIUMTEXT LONGTEXT ENUM SET JSON ' +
  'BINARY VARBINARY TINYBLOB BLOB MEDIUMBLOB LONGBLOB GEOMETRY POINT LINESTRING POLYGON MULTIPOINT MULTILINESTRING MULTIPOLYGON GEOMETRYCOLLECTION'
).split(/\s+/).filter(Boolean))

const FUNCTIONS = new Set((
  'COUNT SUM AVG MIN MAX ROUND CEIL FLOOR ABS MOD COALESCE IFNULL NULLIF CONCAT CONCAT_WS SUBSTRING SUBSTR LEFT RIGHT LENGTH CHAR_LENGTH TRIM LTRIM RTRIM UPPER LOWER REPLACE ' +
  'DATE_FORMAT DATE_ADD DATE_SUB DATEDIFF TIMESTAMPDIFF UNIX_TIMESTAMP FROM_UNIXTIME STR_TO_DATE NOW CURRENT_TIMESTAMP UUID ROW_NUMBER RANK DENSE_RANK LAG LEAD'
).split(/\s+/).filter(Boolean))

const TOKEN_RE = /(--[^\n]*|#[^\n]*|\/\*[\s\S]*?\*\/)|('(?:''|\\.|[^'\\])*'|"(?:""|\\.|[^"\\])*")|(`(?:``|[^`])*`)|(\b\d+(?:\.\d+)?\b)|([A-Za-z_][A-Za-z0-9_$]*)|(<=|>=|<>|!=|:=|[=<>(),;.])/g

function esc(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

export function highlightSql(sql) {
  const text = String(sql == null ? '' : sql)
  if (!text) return ''
  let out = ''
  let last = 0
  let m
  TOKEN_RE.lastIndex = 0
  while ((m = TOKEN_RE.exec(text)) !== null) {
    if (m.index > last) out += esc(text.slice(last, m.index))
    if (m[1]) {
      out += `<span class="tok-comment">${esc(m[1])}</span>`
    } else if (m[2]) {
      out += `<span class="tok-str">${esc(m[2])}</span>`
    } else if (m[3]) {
      out += `<span class="tok-ident">${esc(m[3])}</span>`
    } else if (m[4]) {
      out += `<span class="tok-num">${esc(m[4])}</span>`
    } else if (m[5]) {
      const word = m[5]
      const up = word.toUpperCase()
      if (FUNCTIONS.has(up)) out += `<span class="tok-fn">${esc(word)}</span>`
      else if (TYPES.has(up)) out += `<span class="tok-type">${esc(word)}</span>`
      else if (KEYWORDS.has(up)) out += `<span class="tok-kw">${esc(word)}</span>`
      else out += esc(word)
    } else if (m[6]) {
      out += `<span class="tok-op">${esc(m[6])}</span>`
    }
    last = m.index + m[0].length
  }
  if (last < text.length) out += esc(text.slice(last))
  return out
}
