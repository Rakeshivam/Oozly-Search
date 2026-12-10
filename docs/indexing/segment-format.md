# Oozly Search — Persistent Segment Storage Format (`v1`)

> **Module:** `oozly-core` | **Format Version:** `1` | **Status:** Pure Java 21 Persistent Segment Engine

This specification defines the binary on-disk storage format, write-ahead log (WAL), atomic manifest protocol, checksum verification, and reference-counted segment lifecycle for **Oozly Search**.

---

## 1. Directory Layout

```text
<index-root>/
├── wal/
│   └── wal.log                    # Framed, CRC32-protected write-ahead log
├── staging/
│   └── seg-00000003-.../          # Temporary staging dir (ignored/cleaned on crash)
├── segments/
│   ├── seg-00000001-<id>/
│   │   ├── segment.meta           # Header, version, docCount, file sizes + CRC32 + SHA-256
│   │   ├── terms.dict             # Sorted UTF-8 terms -> df, ttf, postingsOffset, byteLen
│   │   ├── postings.bin           # Delta + VarInt postings & positions (+ skip blocks)
│   │   ├── norms.bin              # VarInt per-doc field lengths (title, body)
│   │   └── stored.bin             # Random-access offset table + stored docId/title/body
│   └── seg-00000002-<id>/
├── deletes/
│   └── seg-00000001-<id>.v4.del   # Immutable generation-scoped tombstones (never mutates segment)
└── manifests/
    ├── manifest-v00000001.bin     # Atomic snapshot of active segments + delete bindings
    ├── manifest-v00000004.bin
    └── CURRENT                    # Atomic pointer to latest committed manifest filename + CRC32
```

---

## 2. Format Compatibility & Integrity Invariants

1. **Magic Numbers & Format Versions**:
   Every binary file starts with a 4-byte ASCII magic header followed by a big-endian 32-bit `FORMAT_VERSION` (`1`):
   - `segment.meta`: `OOZM` (`0x4F4F5A4D`)
   - `terms.dict`: `OOZT` (`0x4F4F5A54`)
   - `postings.bin`: `OOZP` (`0x4F4F5A50`)
   - `norms.bin`: `OOZN` (`0x4F4F5A4E`)
   - `stored.bin`: `OOZS` (`0x4F4F5A53`)
   - `*.del`: `OOZD` (`0x4F4F5A44`)
   - `manifest-v*.bin`: `OOZF` (`0x4F4F5A46`)
   - `wal.log` record: `OOZW` (`0x4F4F5A57`)
   Unsupported versions fail fast with `IncompatibleFormatException`.
2. **Dual-Layer Checksums**:
   - Every data file ends with a 4-byte `CRC32` trailer over all preceding bytes in that file.
   - `segment.meta` records the exact `fileSize` (8 bytes), `CRC32` (4 bytes), and `SHA-256` (32 bytes) of every constituent segment file, followed by its own `CRC32` trailer.
   - Any truncated write, flipped bit, or header mismatch triggers `CorruptIndexException` on open.

---

## 3. Binary Encodings

### 3.1 Unsigned Variable-Byte Integer (`VarInt` / `VarLong`)

- Encodes non-negative integers 7 bits per byte (little-endian 7-bit groups), setting bit `0x80` on every byte except the final byte.
- Values `0..127` take **1 byte**; `128..16,383` take **2 bytes**; max 5 bytes for 32-bit `int` and max 10 bytes for 64-bit `long`.
- Decoder rejects overlong encodings (`> 5` bytes for `int` or `> 10` bytes for `long`) and truncated streams.

### 3.2 Delta + VarInt Positional Postings (`postings.bin`)

For each term slice (`[postingsOffset, postingsOffset + postingsByteLength)`), header byte `compressionMode` selects:
- `1 = DELTA_VARINT` (production default):
  - If `docFreq >= 128`, writes a compact skip-block index (`blockCount` + `(lastDocIdInBlock, relativeByteOffset)` pairs every `128` docs) so `advance(targetDocId)` jumps over whole 128-doc blocks without decoding skipped postings.
  - For each posting `i = 0 .. docFreq - 1`:
    - `deltaDocId = (i == 0) ? docId_0 : (docId_i - docId_{i-1})` (VarInt)
    - `termFreq` (VarInt, `>= 1`)
    - `deltaPos_0 = pos_0`, `deltaPos_k = pos_k - pos_{k-1}` (VarInt repeated `termFreq` times)
- `0 = UNCOMPRESSED_INT32` (benchmark baseline mode):
  - Writes raw fixed-width 32-bit big-endian `int` values for `docId`, `termFreq`, and every `position` for direct size/speed comparison.

---

## 4. File-by-File Binary Specification

### 4.1 `terms.dict`

```text
[Magic: 4B "OOZT"] [Version: 4B int]
[FieldCount: 4B int (2)]
  For each IndexField (ordinal, UTF-8 name):
    [TermCount: 4B int]
    For each sorted term (lexicographic UTF-8 order):
      [TermBytesLen: VarInt] [TermUTF8: N bytes]
      [DocFreq: VarInt]
      [TotalTermFreq: VarLong]
      [PostingsOffset: 8B long]
      [PostingsByteLen: VarInt]
[CRC32 Trailer: 4B int]
```

### 4.2 `norms.bin`

```text
[Magic: 4B "OOZN"] [Version: 4B int] [DocCount: 4B int] [FieldCount: 4B int]
For each IndexField (title, headings, body):
  [FieldNameLen: VarInt] [FieldName UTF-8]
  For localDocId = 0 .. DocCount - 1:
    [TokenLength: VarInt]
[CRC32 Trailer: 4B int]
```

### 4.3 `stored.bin` (Random-Access Document Store)

```text
[Magic: 4B "OOZS"] [Version: 4B int] [DocCount: 4B int]
[OffsetsTable: DocCount x 8B long byte offsets]
For localDocId = 0 .. DocCount - 1:
  [ExternalDocIdLen: VarInt] [ExternalDocId UTF-8]
  [TitleLen: VarInt]         [Title UTF-8]
  [HeadingsLen: VarInt]      [Headings UTF-8]
  [BodyLen: VarInt]          [Body UTF-8]
  [PublishedAtMillis: 8B long (Long.MIN_VALUE if null)]
  [InboundLinkCount: VarInt]
[CRC32 Trailer: 4B int]
```

The upfront `OffsetsTable` enables $O(1)$ random disk seek by `localDocId` without scanning preceding documents.

### 4.4 `deletes/*.del`

```text
[Magic: 4B "OOZD"] [Version: 4B int]
[SegmentIdLen: VarInt] [SegmentId UTF-8]
[Generation: 8B long]
[DeletedCount: VarInt]
[Delta-VarInt sorted localDocIds...]
[CRC32 Trailer: 4B int]
```

---

## 5. Atomic Publication, WAL & Crash Recovery

```mermaid
sequenceDiagram
    autonumber
    participant Writer as PersistentIndexWriter
    participant WAL as wal/wal.log
    participant Stage as staging/seg-N
    participant Segs as segments/seg-N
    participant Man as manifests/manifest-vG
    participant Cur as manifests/CURRENT

    Writer->>WAL: Append framed CRC32 record + fsync
    Note over Writer,Stage: On flush or commit
    Writer->>Stage: Write terms, postings, norms, stored, segment.meta + fsync
    Writer->>Segs: Atomic move staging/seg-N -> segments/seg-N
    Writer->>Man: Write manifest-vG.bin.tmp + fsync -> atomic rename manifest-vG.bin
    Writer->>Cur: Write CURRENT.tmp + fsync -> atomic replace CURRENT
    Writer->>WAL: Truncate/checkpoint WAL up to lastWalSeqNo
```

### Crash & Reader Safety Guarantees

1. **Readers Never Observe Partial Segments**: Readers only resolve segments listed in the committed `manifest-vG.bin` pointed to by `CURRENT`. Staging directories and `.tmp` files are invisible to readers.
2. **Crash During Flush or Merge**: Incomplete `staging/*` or `*.tmp` files are deleted on reopen; `CURRENT` still points to the last intact committed manifest, and uncheckpointed WAL records are replayed deterministically.
3. **Crash Mid-WAL Append**: A trailing half-written WAL frame fails its `CRC32` or length check and is cleanly truncated at the last valid frame boundary without corrupting prior committed operations.
4. **Reference-Counted Segment Deletion**: Active query snapshots hold reference leases (`SnapshotLease`). Merged/obsolete segments are queued for deletion and physically removed only after every active reader snapshot referencing them reaches `refCount == 0`.
