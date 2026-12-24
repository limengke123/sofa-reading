Reading fonts live here but the .ttf binaries are not committed.
Run `scripts/fetch-fonts.sh` (CI does this automatically) to download:
- Literata.ttf — serif reading font (variable opsz/wght), SIL OFL 1.1
- Atkinson-Regular.ttf / Atkinson-Bold.ttf — sans option, SIL OFL 1.1
Without them the app falls back to the system serif/sans.
