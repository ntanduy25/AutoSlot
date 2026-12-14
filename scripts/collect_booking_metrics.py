"""Collect deterministic simulator metrics from Android instrumentation logcat output."""
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1]
logs = root / "app/build/outputs/androidTest-results/connected/debug"
results = {}
for log in sorted(logs.rglob("logcat-*.txt"), key=lambda p: p.stat().st_mtime):
    for line in log.read_text(encoding="utf-8", errors="replace").splitlines():
        if "PIPELINE_RESULT " in line:
            report = json.loads(line.split("PIPELINE_RESULT ", 1)[1])
            results[report["scenario"]] = report
if not results:
    raise SystemExit("No pipeline metrics found. Run BookingPipelineDeviceTest with the simulator installed first.")
output = root / "app/build/reports/booking-simulation.json"
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps(list(results.values()), ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(output)
for name, result in results.items():
    stats = result["stats"]
    print(f"{name}: successes={stats['successes']} submissions={stats['submissions']} "
          f"duplicates={stats['duplicates']} selector_accuracy={result['selector_accuracy']:.0%} "
          f"last_booking_latency_ms={result['last_booking_latency_ms']}")
