import importlib.util
from pathlib import Path

import pyarrow as pa
import pyarrow.parquet as pq
import pytest

spec = importlib.util.spec_from_file_location("report_storage", Path(__file__).parents[1] / "report_storage.py")
storage = importlib.util.module_from_spec(spec)
spec.loader.exec_module(storage)


def test_recompression_preserves_scientific_values_ids_and_nested_payloads(tmp_path):
    source, target = tmp_path / "source.parquet", tmp_path / "target.parquet"
    table = pa.table({
        "entity_id": [9007199254740993, 2, 3],
        "event_type": ["micro_update", "wait", "micro_update"],
        "speed": [12.3456789012345, 0.0, float("nan")],
        "acceleration": [-2.75, None, 0.01],
        "waiting_time": [0.0, 123.5, None],
        "data": ['{"speed":12.3456789012345,"acceleration":-2.75}', None, '{}'],
        "capacity_data_v1": [{"vehicle_id": 9007199254740993}, None, {"vehicle_id": 3}],
    }).replace_schema_metadata({b"run": b"scientific-run"})
    pq.write_table(table, source, compression="snappy")
    original = source.read_bytes()
    result = storage.compact_report(source, target, batch_rows=2)
    assert result["verified"]
    assert source.read_bytes() == original
    restored = pq.read_table(target)
    assert restored.schema.equals(table.schema, check_metadata=True)
    assert restored["entity_id"].to_pylist()[0] == 9007199254740993
    assert restored["acceleration"].to_pylist() == [-2.75, None, 0.01]
    assert restored["waiting_time"].to_pylist() == [0.0, 123.5, None]
    assert pq.ParquetFile(target).metadata.row_group(0).column(0).compression == "ZSTD"
    with pytest.raises(ValueError):
        storage.compact_report(source, target)
    with pytest.raises(ValueError):
        storage.compact_report(source, source)


def test_inventory_reports_real_column_bytes_bounded_sample_and_unclosed_files(tmp_path):
    pq.write_table(pa.table({"event_type": ["speed", "wait", "speed"], "tick": [1, 2, 3]}),
                   tmp_path / "closed.parquet", compression="snappy")
    (tmp_path / "unclosed.parquet").write_bytes(b"PAR1")
    result = storage.inspect_reports(tmp_path, sample_rows=2)
    assert result["files"] == 2
    assert result["readable_rows"] == 3
    assert result["sampled_rows"] == 2
    assert result["sample_event_counts"] == {"speed": 1, "wait": 1}
    assert result["compressed_bytes_by_column"]["event_type"] > 0
    assert len(result["unreadable_files"]) == 1


def test_failed_recompression_never_publishes_output(tmp_path):
    source, target = tmp_path / "broken.parquet", tmp_path / "target.parquet"
    source.write_bytes(b"PAR1")
    with pytest.raises(pa.ArrowException):
        storage.compact_report(source, target)
    assert not target.exists()
    assert not list(tmp_path.glob(".htc-compact-*"))
