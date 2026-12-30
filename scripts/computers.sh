# Where the test computers are. Read by remote.sh; the other scripts only say mac, windows and linux.
# The names, users and limits of real computers stay out of the repository: they are in docs/local/computers.conf, which git ignores.
# scripts/computers.example.conf says what goes into it. It is looked for here, in this order:
#   $TESERACT_COMPUTERS, docs/local of this folder, docs/local of the main folder if this is a worktree of it
find_computers() { # <top of the working tree>
  if [ -n "${TESERACT_COMPUTERS:-}" ]; then
    [ -f "$TESERACT_COMPUTERS" ] && echo "$TESERACT_COMPUTERS" && return
    echo "TESERACT_COMPUTERS names a file that is not there: $TESERACT_COMPUTERS" >&2; return 2
  fi
  local file main; main=$(dirname "$(git -C "$1" rev-parse --path-format=absolute --git-common-dir)")
  for file in "$1/docs/local/computers.conf" "$main/docs/local/computers.conf"; do
    if [ -f "$file" ]; then echo "$file"; return; fi
  done
  echo "There is no docs/local/computers.conf, so nobody knows which computers to use." >&2
  echo "Copy scripts/computers.example.conf there and fill it in, or do it all on this computer as in docs/operations.md." >&2
  return 2
}
