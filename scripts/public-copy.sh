#!/usr/bin/env bash
# Makes the copy that may become public, in build/public/Teseract: the files of one commit, without our history and without what is only ours.
#   public-copy.sh <commit>            the files, and all checks
#   public-copy.sh <commit> --commit   also a new repository with one first commit, by exactly the name and address in public-copy.toml
# Nothing is sent anywhere, and no remote is set. What stays out and what is mended is in public-copy.toml. The names that must never
# go out come from docs/local, which git ignores, and from the history; without them it refuses to work.
exec python3 "$(dirname "$0")/public_copy.py" "$@"
