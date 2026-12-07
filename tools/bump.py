# شغّله بعد أي تعديل على index.html ثم ارفع الملفين: يرفع رقم الإصدار ويحسب البصمة
import hashlib, json, pathlib
a = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets"
v = json.loads((a / "version.json").read_text())
v["v"] += 1
v["sha256"] = hashlib.sha256((a / "index.html").read_bytes()).hexdigest()
(a / "version.json").write_text(json.dumps(v))
print("version", v["v"])
