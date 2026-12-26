"""Entry point used by PyInstaller and for running from source."""
from cleantorrent.app import main

if __name__ == "__main__":
    raise SystemExit(main())
