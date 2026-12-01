#!/usr/bin/env python3
"""Inspect closed Parquet reports, or recompress one without removing its source.

Requires pyarrow. Run only against reports whose writers have stopped.
"""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import tempfile

import pyarrow as pa
import pyarrow.parquet as pq


def inspect_reports(root, sample_rows=10000):
    root = Path(root)
    files = [root] if root.is_file() else sorted(root.rglob("*.parquet"))
    columns, labels = Counter(), Counter()
    codecs = Counter()
    rows = size = sampled = 0
    errors = []
    for path in files:
        size += path.stat().st_size
        try:
            with pq.ParquetFile(path) as report:
                rows += report.metadata.num_rows
                for group in range(report.metadata.num_row_groups):
                    metadata = report.metadata.row_group(group)
                    for index in range(metadata.num_columns):
                        column = metadata.column(index)
                        columns[column.path_in_schema] += column.total_compressed_size
                        codecs[column.compression] += column.total_compressed_size
                if sampled < sample_rows and "event_type" in report.schema_arrow.names:
                    for batch in report.iter_batches(
                        batch_size=min(4096, sample_rows - sampled), columns=["event_type"]
                    ):
                        values = batch.column(0).slice(0, sample_rows - sampled).to_pylist()
                        labels.update(str(value) for value in values)
                        sampled += len(values)
                        if sampled >= sample_rows:
                            break
        except (OSError, pa.ArrowException) as error:
            errors.append({"path": str(path), "error": str(error)})
    return {
        "files": len(files), "file_bytes": size, "readable_rows": rows,
        "compressed_bytes_by_column": dict(columns.most_common()),
        "compressed_bytes_by_codec": dict(codecs.most_common()),
        "sampled_rows": sampled,
        "sample_event_counts": dict(labels.most_common()),
        "sample_note": "First rows in sorted files; not a representative distribution or per-event disk size.",
        "unreadable_files": errors,
    }


def compact_report(source, destination, level=3, batch_rows=65536):
    source, destination = Path(source).resolve(), Path(destination).resolve()
    if source == destination or destination.exists():
        raise ValueError("Destination must be a new file distinct from the source")
    if not 1 <= level <= 22 or batch_rows <= 0:
        raise ValueError("Use level 1..22 and a positive batch size")
    # The source stays intact even if the filesystem fills or verification fails.
    before = source.stat()
    descriptor, temporary = tempfile.mkstemp(prefix=".htc-compact-", dir=destination.parent)
    os.close(descriptor)
    try:
        with pq.ParquetFile(source) as original:
            with pq.ParquetWriter(
                temporary, original.schema_arrow, compression="zstd", compression_level=level,
                version="2.6", write_page_checksum=True,
            ) as writer:
                for batch in original.iter_batches(batch_size=batch_rows):
                    writer.write_batch(batch)
            with pq.ParquetFile(temporary, page_checksum_verification=True) as result:
                if not original.schema_arrow.equals(result.schema_arrow, check_metadata=True):
                    raise ValueError("Schema or metadata changed during recompression")
                if original.metadata.num_rows != result.metadata.num_rows:
                    raise ValueError("Row count changed during recompression")
                for left, right in zip(
                    original.iter_batches(batch_size=batch_rows),
                    result.iter_batches(batch_size=batch_rows), strict=True,
                ):
                    # Compare serialized Arrow values, including NaNs and int64 identities,
                    # without converting scientific values through JSON or floating-point IDs.
                    if left.serialize().to_pybytes() != right.serialize().to_pybytes():
                        raise ValueError("Report values changed during recompression")
        after = source.stat()
        if (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
            raise ValueError("Source changed; stop its writer before recompressing")
        with open(temporary, "rb") as completed:
            os.fsync(completed.fileno())
        # Hard linking publishes a complete file and refuses an existing destination atomically.
        os.link(temporary, destination)
        return {"source_bytes": before.st_size, "destination_bytes": destination.stat().st_size,
                "source_preserved": True, "verified": True}
    finally:
        os.unlink(temporary)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    inspect = commands.add_parser("inspect", help="Read metadata and a bounded event-label sample")
    inspect.add_argument("path", type=Path)
    inspect.add_argument("--sample-rows", type=int, default=10000)
    compact = commands.add_parser("compact", help="Losslessly recompress a closed file to a new path")
    compact.add_argument("source", type=Path)
    compact.add_argument("destination", type=Path)
    compact.add_argument("--level", type=int, default=3)
    args = parser.parse_args()
    if args.command == "inspect":
        if not args.path.exists() or args.sample_rows < 0:
            parser.error("Use an existing path and a nonnegative sample size")
        result = inspect_reports(args.path, args.sample_rows)
    else:
        result = compact_report(args.source, args.destination, args.level)
    print(json.dumps(result, indent=2))
    if args.command == "inspect" and result["unreadable_files"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
