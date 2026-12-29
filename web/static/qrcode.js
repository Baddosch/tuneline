/**
 * Lightweight, zero-dependency QR Code SVG generator (ISO/IEC 18004 Byte Mode, EC Level M, Versions 1–8).
 * Generates crisp, high-contrast SVG QR codes for TuneLine WebRTC invite URLs (up to 152 UTF-8 bytes).
 */
(function (root) {
  "use strict";

  // GF(256) exp/log tables with primitive polynomial 0x11d
  const EXP = new Uint8Array(512);
  const LOG = new Uint8Array(256);
  (function initGF() {
    let x = 1;
    for (let i = 0; i < 255; i++) {
      EXP[i] = x;
      LOG[x] = i;
      x <<= 1;
      if (x & 0x100) x ^= 0x11d;
    }
    for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
  })();

  function gfMul(a, b) {
    return (a === 0 || b === 0) ? 0 : EXP[LOG[a] + LOG[b]];
  }

  function rsGeneratorPoly(degree) {
    let poly = [1];
    for (let i = 0; i < degree; i++) {
      const next = new Array(poly.length + 1).fill(0);
      const factor = EXP[i];
      for (let j = 0; j < poly.length; j++) {
        next[j] ^= poly[j];
        next[j + 1] ^= gfMul(poly[j], factor);
      }
      poly = next;
    }
    return poly;
  }

  function rsRemainder(data, ecLen) {
    const gen = rsGeneratorPoly(ecLen);
    const rem = new Uint8Array(ecLen);
    for (let i = 0; i < data.length; i++) {
      const factor = data[i] ^ rem[0];
      for (let j = 0; j < ecLen - 1; j++) rem[j] = rem[j + 1];
      rem[ecLen - 1] = 0;
      if (factor !== 0) {
        for (let j = 0; j < ecLen; j++) {
          rem[j] ^= gfMul(gen[j + 1], factor);
        }
      }
    }
    return rem;
  }

  // Version 1..8 tables for Error Correction Level M
  // [version, totalCodewords, ecPerBlock, blocksGroup1, dataPerBlock1, blocksGroup2, dataPerBlock2, alignPositions]
  const VERSIONS_M = [
    null,
    { v: 1, total: 26, ec: 10, g1: 1, d1: 16, g2: 0, d2: 0, align: [] },
    { v: 2, total: 44, ec: 16, g1: 1, d1: 28, g2: 0, d2: 0, align: [6, 18] },
    { v: 3, total: 70, ec: 26, g1: 1, d1: 44, g2: 0, d2: 0, align: [6, 22] },
    { v: 4, total: 100, ec: 18, g1: 2, d1: 32, g2: 0, d2: 0, align: [6, 26] },
    { v: 5, total: 134, ec: 24, g1: 2, d1: 43, g2: 0, d2: 0, align: [6, 30] },
    { v: 6, total: 172, ec: 16, g1: 4, d1: 27, g2: 0, d2: 0, align: [6, 34] },
    { v: 7, total: 196, ec: 18, g1: 4, d1: 31, g2: 0, d2: 0, align: [6, 22, 38] },
    { v: 8, total: 242, ec: 22, g1: 2, d1: 38, g2: 2, d2: 39, align: [6, 24, 42] }
  ];

  // Precomputed 15-bit format info strings for EC Level M (00) + mask 0..7
  const FORMAT_BITS_M = [
    0x5412, 0x5125, 0x5E7C, 0x5B4B, 0x45F9, 0x40CE, 0x4F97, 0x4AA0
  ];

  // Precomputed 18-bit version info for versions 7..8
  const VERSION_BITS = {
    7: 0x07C94,
    8: 0x085BC
  };

  function utf8Bytes(str) {
    if (typeof TextEncoder !== "undefined") {
      return Array.from(new TextEncoder().encode(str));
    }
    const out = [];
    for (let i = 0; i < str.length; i++) {
      let c = str.charCodeAt(i);
      if (c < 0x80) out.push(c);
      else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      else out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
    }
    return out;
  }

  function pickVersion(byteLen) {
    for (let v = 1; v < VERSIONS_M.length; v++) {
      const spec = VERSIONS_M[v];
      const dataCap = spec.g1 * spec.d1 + spec.g2 * spec.d2;
      // 4 bits mode + 8 bits length + byteLen*8
      if (byteLen + 2 <= dataCap) return spec;
    }
    return null;
  }

  function buildCodewords(bytes, spec) {
    const dataCap = spec.g1 * spec.d1 + spec.g2 * spec.d2;
    const bits = [];
    const pushBits = (val, count) => {
      for (let i = count - 1; i >= 0; i--) bits.push((val >> i) & 1);
    };

    pushBits(0b0100, 4); // Byte mode
    pushBits(bytes.length, 8);
    for (const b of bytes) pushBits(b, 8);

    const maxBits = dataCap * 8;
    const termLen = Math.min(4, maxBits - bits.length);
    for (let i = 0; i < termLen; i++) bits.push(0);
    while (bits.length % 8 !== 0) bits.push(0);

    const dataBytes = [];
    for (let i = 0; i < bits.length; i += 8) {
      let byte = 0;
      for (let b = 0; b < 8; b++) byte = (byte << 1) | bits[i + b];
      dataBytes.push(byte);
    }
    const padBytes = [0xEC, 0x11];
    let padIdx = 0;
    while (dataBytes.length < dataCap) {
      dataBytes.push(padBytes[padIdx++ % 2]);
    }

    // Split into RS blocks & interleave
    const dataBlocks = [];
    const ecBlocks = [];
    let offset = 0;
    const pushGroup = (numBlocks, len) => {
      for (let i = 0; i < numBlocks; i++) {
        const block = dataBytes.slice(offset, offset + len);
        offset += len;
        dataBlocks.push(block);
        ecBlocks.push(Array.from(rsRemainder(block, spec.ec)));
      }
    };
    pushGroup(spec.g1, spec.d1);
    pushGroup(spec.g2, spec.d2);

    const finalBytes = [];
    const maxDataLen = Math.max(spec.d1, spec.d2);
    for (let i = 0; i < maxDataLen; i++) {
      for (const blk of dataBlocks) {
        if (i < blk.length) finalBytes.push(blk[i]);
      }
    }
    for (let i = 0; i < spec.ec; i++) {
      for (const ec of ecBlocks) {
        finalBytes.push(ec[i]);
      }
    }
    return finalBytes;
  }

  function buildMatrix(text) {
    const bytes = utf8Bytes(String(text || ""));
    const spec = pickVersion(bytes.length);
    if (!spec) return null;

    const size = spec.v * 4 + 17;
    const grid = Array.from({ length: size }, () => new Int8Array(size)); // 0=unset, 1=dark, -1=light
    const reserved = Array.from({ length: size }, () => new Uint8Array(size));

    const setFunc = (r, c, dark) => {
      if (r < 0 || r >= size || c < 0 || c >= size) return;
      grid[r][c] = dark ? 1 : -1;
      reserved[r][c] = 1;
    };

    const drawFinder = (top, left) => {
      for (let dr = -1; dr <= 7; dr++) {
        for (let dc = -1; dc <= 7; dc++) {
          const r = top + dr;
          const c = left + dc;
          if (r < 0 || r >= size || c < 0 || c >= size) continue;
          const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
          const border = dr === 0 || dr === 6 || dc === 0 || dc === 6;
          const center = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
          setFunc(r, c, inOuter && (border || center));
        }
      }
    };

    drawFinder(0, 0);
    drawFinder(0, size - 7);
    drawFinder(size - 7, 0);

    // Alignment patterns
    const pos = spec.align;
    for (let i = 0; i < pos.length; i++) {
      for (let j = 0; j < pos.length; j++) {
        const cr = pos[i];
        const cc = pos[j];
        if (reserved[cr][cc]) continue;
        for (let dr = -2; dr <= 2; dr++) {
          for (let dc = -2; dc <= 2; dc++) {
            const dark = Math.max(Math.abs(dr), Math.abs(dc)) !== 1;
            setFunc(cr + dr, cc + dc, dark);
          }
        }
      }
    }

    // Timing patterns
    for (let i = 8; i < size - 8; i++) {
      if (!reserved[6][i]) setFunc(6, i, i % 2 === 0);
      if (!reserved[i][6]) setFunc(i, 6, i % 2 === 0);
    }

    // Dark module + reserve format areas
    setFunc(size - 8, 8, true);
    for (let i = 0; i < 9; i++) {
      if (!reserved[8][i]) reserved[8][i] = 1;
      if (!reserved[i][8]) reserved[i][8] = 1;
    }
    for (let i = 0; i < 8; i++) {
      if (!reserved[8][size - 1 - i]) reserved[8][size - 1 - i] = 1;
      if (!reserved[size - 1 - i][8]) reserved[size - 1 - i][8] = 1;
    }

    // Version info for v >= 7
    if (spec.v >= 7 && VERSION_BITS[spec.v]) {
      const vBits = VERSION_BITS[spec.v];
      for (let i = 0; i < 18; i++) {
        const dark = ((vBits >> i) & 1) === 1;
        const a = Math.floor(i / 3);
        const b = size - 11 + (i % 3);
        setFunc(a, b, dark);
        setFunc(b, a, dark);
      }
    }

    // Place data bits (mask 0: (r + c) % 2 === 0)
    const codewords = buildCodewords(bytes, spec);
    let bitIdx = 0;
    const totalBits = codewords.length * 8;
    const maskId = 0;

    for (let right = size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      const upward = ((right + 1) & 2) === 0;
      for (let step = 0; step < size; step++) {
        const r = upward ? (size - 1 - step) : step;
        for (let dx = 0; dx < 2; dx++) {
          const c = right - dx;
          if (reserved[r][c]) continue;
          let bit = 0;
          if (bitIdx < totalBits) {
            bit = (codewords[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1;
            bitIdx++;
          }
          if ((r + c) % 2 === 0) bit ^= 1;
          grid[r][c] = bit ? 1 : -1;
        }
      }
    }

    // Write format bits for Level M + mask 0
    const fmt = FORMAT_BITS_M[maskId];
    for (let i = 0; i <= 5; i++) grid[8][i] = ((fmt >> (14 - i)) & 1) ? 1 : -1;
    grid[8][7] = ((fmt >> 8) & 1) ? 1 : -1;
    grid[8][8] = ((fmt >> 7) & 1) ? 1 : -1;
    grid[7][8] = ((fmt >> 6) & 1) ? 1 : -1;
    for (let i = 9; i < 15; i++) grid[14 - i][8] = ((fmt >> (14 - i)) & 1) ? 1 : -1;
    for (let i = 0; i < 8; i++) grid[8][size - 1 - i] = ((fmt >> i) & 1) ? 1 : -1;
    for (let i = 8; i < 15; i++) grid[size - 15 + i][8] = ((fmt >> i) & 1) ? 1 : -1;

    return grid;
  }

  function renderQrSvg(text, sizePx = 220) {
    const matrix = buildMatrix(text);
    if (!matrix) return "";
    const n = matrix.length;
    const quiet = 3;
    const total = n + quiet * 2;
    let d = "";
    for (let r = 0; r < n; r++) {
      for (let c = 0; c < n; c++) {
        if (matrix[r][c] === 1) {
          d += `M${c + quiet},${r + quiet}h1v1h-1z`;
        }
      }
    }
    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${total} ${total}" width="${sizePx}" height="${sizePx}" shape-rendering="crispEdges" role="img" aria-label="QR-Code zum Beitreten">` +
      `<rect width="${total}" height="${total}" fill="#FFFFFF" rx="1.5"/>` +
      `<path d="${d}" fill="#141726"/></svg>`;
  }

  const exported = { buildMatrix, renderQrSvg };
  if (typeof module !== "undefined" && module.exports) {
    module.exports = exported;
  } else {
    root.TuneLineQR = exported;
  }
})(typeof window !== "undefined" ? window : globalThis);
