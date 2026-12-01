# Report storage

New runs default to Parquet with ZSTD level 3. `HTC_REPORT_PARQUET_COMPRESSION`
(`zstd`, `snappy`, `gzip`, `uncompressed`) and `HTC_REPORT_PARQUET_ZSTD_LEVEL`
override the codec and level at process startup. Beluga single-node and four-node
Compose configurations forward these variables. An env-file entry alone does not
forward a variable unless Compose declares it. Recreate stopped services with the
updated Compose configuration before starting a new simulation.

This change retains every event, timestamp and payload field. It does not sample
speed or acceleration, round numbers, discard waiting times or change SimEDaPE's
input schema. JSON payloads remain compatible with current readers. Typed capacity
encoding remains opt-in: readers must support `capacity_data_v1` before enabling it.
Compression alone cannot bound output size; the number of events still matters.

## Inspect before choosing a reduced reporting profile

Install `pyarrow>=18` in a Python environment and run:

```bash
python scripts/report_storage.py inspect /path/to/output/reports/parquet --sample-rows 10000
```

The tool reads all file footers to count rows and compressed column-chunk bytes,
then reads a bounded sample of event labels. The sample is a prefix in file order,
not an unbiased event-frequency estimate. Column bytes exclude file-level overhead;
file bytes include it. Missing footers are reported as errors, not as empty files.
Stop writers before inspection: active files may not yet have readable footers.
Measure the surrounding output directories separately because the Docker volume can
contain multiple runs and files other than Parquet reports.

Do not disable scientific observations solely from a label-frequency sample. First
establish required temporal resolution for MICRO validation, emissions and SimEDaPE.
Diagnostics, repeated payload fields, duplicates and old runs should be assessed
separately from those observations.

## Recompress an existing closed report

```bash
python scripts/report_storage.py compact old.snappy.parquet /other-disk/new.zstd.parquet --level 3
```

The destination must not exist. Batches are bounded in memory; all columns,
nested values, schema metadata and row order are preserved. Before publishing the
destination, the tool checks schema, row count and serialized Arrow values against
the source (including large integer identities, NaNs and scientific measurements).
It refuses a source whose size or modification time changed. Writers must still
be stopped; this check is not a substitute for exclusive access to the input.

The source is never deleted or overwritten. Failed writes/verification remove the
temporary destination. The destination filesystem must support hard links, used to
publish the verified file without overwriting an existing destination. Allow free
space for the complete new file, preferably on another filesystem if the original
is full. Compare measured sizes; savings depend on the actual payloads. Keep the
original until downstream readers have been checked. Do not leave both copies in
the same scanned input directory: readers could count the run twice.

## Beluga cleanup

`htc-beluga-distributed_engine_output` contains persistent output across runs.
Deleting its contents discards those results, including the interrupted simulation.
Stop every container using the volume before clearing it. Clear only the explicitly
selected volume, not all Docker volumes or broker data. Cleaned files are not
recoverable through Docker. Do not restart the interrupted simulation expecting
its output to resume consistently after deletion; start a new run.

Btrfs storage and Docker daemon contexts can differ from the terminal's root
filesystem. Check usage at the actual volume mount, not just `/var/lib/docker`.
Recompression and output cleanup do not fix an independently stalled actor protocol.
