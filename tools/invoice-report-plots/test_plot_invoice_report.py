import csv
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import plot_invoice_report as plot


LEGACY_HEADER = (
    "hash,sender,dest,amt,max_fees,path_finder,search_limit_paths,search_returned_paths,"
    "search_investigated_states,search_expanded_edges,search_excluded_capacity,"
    "search_excluded_visited_state,search_excluded_cycle,search_excluded_max_hops,"
    "search_excluded_cost,filtered_policy,filtered_capacity,filtered_local_liquidity,"
    "filtered_max_fees,candidate_paths,attempted_paths,attempt_failed_temporary_channel,"
    "attempt_failed_expiry_too_soon,attempt_failed_local_liquidity,attempt_failed_timeout,"
    "attempt_failed_unknown,success"
).split(",")
ADDED_COUNTERS = [
    "attempt_failed_fee_insufficient",
    "attempt_failed_incorrect_cltv_expiry",
    "attempt_failed_incorrect_payment_details",
]


def write_report(path, header, attempts, counters):
    row = dict.fromkeys(header, 0)
    row.update(
        hash=path.stem,
        sender="sender",
        dest="receiver",
        amt=1000,
        max_fees=20,
        path_finder="lnd",
        search_limit_paths=64,
        search_returned_paths=attempts,
        search_expanded_edges=12,
        candidate_paths=attempts,
        attempted_paths=attempts,
        success="false",
    )
    row.update(counters)
    with path.open("w", newline="", encoding="utf-8") as report:
        writer = csv.DictWriter(report, fieldnames=header)
        writer.writeheader()
        writer.writerow(row)


class InvoiceReportPlotTest(unittest.TestCase):
    def setUp(self):
        temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(temp_dir.cleanup)
        self.directory = Path(temp_dir.name)
        self.legacy = self.directory / "legacy_invoice.fixture.csv"
        self.current = self.directory / "current_invoice.fixture.csv"
        write_report(self.legacy, LEGACY_HEADER, 1, {"attempt_failed_unknown": 1})
        write_report(self.current, LEGACY_HEADER + ADDED_COUNTERS, 6, dict(zip(ADDED_COUNTERS, (1, 2, 3))))

    def test_legacy_report_defaults_missing_counters_to_zero(self):
        record, = plot.load_records([self.legacy])

        self.assertEqual(record.attempt_failed_unknown, 1)
        self.assertEqual([getattr(record, field) for field in ADDED_COUNTERS], [0, 0, 0])

    def test_current_report_loads_new_counters_as_integers(self):
        record, = plot.load_records([self.current])

        counters = [getattr(record, field) for field in ADDED_COUNTERS]
        self.assertEqual(counters, [1, 2, 3])
        self.assertTrue(all(type(counter) is int for counter in counters))

    def test_cli_charts_all_attempts_from_mixed_formats(self):
        output_dir = self.directory / "figures"
        script = Path(plot.__file__).resolve()
        result = subprocess.run(
            [sys.executable, "-B", str(script), str(self.legacy), str(self.current), "--output-dir", str(output_dir)],
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        chart = (output_dir / "attempt_result_breakdown.pdf").read_text(encoding="latin-1")
        for label in ("insufficient fee", "incorrect CLTV expiry", "incorrect payment details"):
            self.assertIn(f"({label}) Tj", chart)

        # Filled PDF rectangles wider than the legend swatches are stacked bar segments.
        rectangles = re.findall(r"(?m)^[\d.]+ [\d.]+ ([\d.]+) ([\d.]+) re B$", chart)
        heights = sorted(float(height) for width, height in rectangles if float(width) > 11)
        self.assertEqual(len(heights), 4)
        fee, cltv, details, legacy = heights
        for height, share in zip((fee, cltv, details), (1 / 6, 2 / 6, 3 / 6)):
            self.assertAlmostEqual(height, legacy * share, delta=0.02)


if __name__ == "__main__":
    unittest.main()
