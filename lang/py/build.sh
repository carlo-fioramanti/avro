#!/usr/bin/env bash

# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

set -eu

usage() {
  echo "Usage: $0 {clean|dist|doc|lint|format|typechecks}"
  exit 1
}

clean() {
  git clean -xdf '*.avpr' \
                 '*.avsc' \
                 '*.egg-info' \
                 '*.py[co]' \
                 '__pycache__' \
                 '.tox' \
                 'avro/test/interop' \
                 'dist' \
                 'docs/build' \
                 'userlogs'
}

dist() (
  local destination
  destination=$(
    d=../../dist/py
    mkdir -p "$d"
    cd -P "$d"
    pwd
  )
  uv build --out-dir "${destination}"
)

doc() {
  local doc_dir version
  version=$(cat ../../share/VERSION.txt)
  doc_dir="../../build/avro-doc-$version/api/py"
  uv run sphinx-build -b html docs/source/ docs/build/html
  mkdir -p "$doc_dir"
  cp -a docs/build/* "$doc_dir"
}

lint() {
  uv run ruff check .
}

format() {
  uv run ruff format --diff .
}

typechecks() {
  uv run mypy avro/
}

main() {
  (( $# )) || usage
  for target; do
    case "$target" in
      clean) clean;;
      dist) dist;;
      doc) doc;;
      lint) lint;;
      format) format;;
      typechecks) typechecks ;;
      *) usage;;
    esac
  done
}

main "$@"
