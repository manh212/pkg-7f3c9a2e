import argparse
from zipfile import ZipFile


def check_archive(path):
    identifiers = [
        "pkg-7f3c9a2e",
        "pkg-3b9e6f20",
        "meridian-data",
        "UDkJ892xlngYMBLm0A",
    ]
    forbidden = [value.encode(encoding) for value in identifiers for encoding in ("utf-8", "utf-16-le")]
    overlap = max(map(len, forbidden)) - 1
    failures = []
    with ZipFile(path) as archive:
        for item in archive.infolist():
            if item.is_dir():
                continue
            if any(value in item.filename.encode() for value in forbidden):
                failures.append(item.filename)
                continue
            with archive.open(item) as source:
                tail = b""
                while chunk := source.read(1024 * 1024):
                    data = tail + chunk
                    if any(value in data for value in forbidden):
                        failures.append(item.filename)
                        break
                    tail = data[-overlap:]
    if failures:
        raise SystemExit("Development repository identifier in: " + ", ".join(failures))
    print("No known development repository identifiers found in APK entries.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    check_archive(parser.parse_args().apk)
