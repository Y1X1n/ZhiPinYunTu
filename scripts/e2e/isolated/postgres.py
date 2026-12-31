"""Run actual talent repositories in a disposable PostgreSQL container without published ports."""

import argparse
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
SERVICE = ROOT / "backend/zpy-talent-service"
SCRIPT = r"""
set -euo pipefail
export HOME=/tmp PGDATA=/tmp/gjtest
initdb --auth=trust --encoding=UTF8 --locale=C --no-sync -D "$PGDATA" >/dev/null
pg_ctl -D "$PGDATA" -o "-c listen_addresses=127.0.0.1 -c shared_preload_libraries=pg_stat_statements -c jit=off -c statement_timeout=60000 -k /tmp" -l /tmp/pg.log -w start >/dev/null
createdb -h /tmp gjtest
psql -h /tmp -d gjtest -X -q -v ON_ERROR_STOP=1 -c 'CREATE EXTENSION pg_stat_statements; CREATE TABLE public.gj_disposable_fixture(marker int)'
postgres --version
echo READY
read -r -t 360 finished || true
"""

CLIENT = r"""
set -euo pipefail
export HOME=/tmp
/jdk/bin/java -XX:ActiveProcessorCount=3 -Xmx1024m -XX:-UsePerfData \
  -Duser.home=/tmp -Dfile.encoding=UTF-8 -cp '/test/classes:/test/lib/*' \
  com.zhipinyuntu.talent.inventory.core.GuojinPg "$@"
"""


def stage(folder, jdk):
    """Stage files readable by the unprivileged database user, without mounting the workspace."""
    report = next(
        (SERVICE / "target/surefire-reports").glob("TEST-*.InventoryBoundaryTest.xml")
    )
    prop = ET.parse(report).find("./properties/property[@name='java.class.path']")
    jars = [
        Path(x) for x in prop.attrib["value"].split(os.pathsep) if x.endswith(".jar")
    ]
    lib = folder / "lib"
    lib.mkdir()
    for i, jar in enumerate(jars):
        dest = lib / f"{i:04}-{jar.name}"
        shutil.copyfile(jar, dest)
    classes = folder / "classes"
    for module in (ROOT / "backend/zpy-common", SERVICE):
        source = module / "target/classes/com/zhipinyuntu"
        shutil.copytree(source, classes / "com/zhipinyuntu", dirs_exist_ok=True)
    shutil.copytree(
        SERVICE / "src/main/resources/db/migration", classes / "db/migration"
    )
    # Reading the operator name on an approval joins the initial user schema. No real users are imported.
    (classes / "users").mkdir()
    shutil.copyfile(
        ROOT / "backend/zpy-user-service/src/main/resources/db/migration/V1__init.sql",
        classes / "users/V1__init.sql",
    )
    subprocess.run(
        [
            str(jdk / "bin/javac"),
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-d",
            str(classes),
            "-cp",
            str(classes) + os.pathsep + str(lib / "*"),
            str(HERE / "GuojinPg.java"),
        ],
        check=True,
    )


def reconcile(payload, name):
    sys.path.insert(0, str(HERE.parent))
    from gj_run import Blocked
    from guojin_checks import evaluation_sql, verify_development

    data = json.loads(payload)
    ids = data["ids"]

    class Replay:
        def __init__(self):
            self.failures = []
            self.count = 0

        def data(self, method, path):
            if method != "GET":
                raise AssertionError(method)
            return data["responses"][path]

        def check(self, condition, message):
            self.count += 1
            if not condition:
                self.failures.append(message)

    def lookup(evid):
        query = evaluation_sql(ids["companyId"], ids["employeeId"], evid)
        sql = f"BEGIN READ ONLY; SELECT row_to_json(r) FROM ({query}) r; ROLLBACK"
        row = subprocess.check_output(
            [
                "docker",
                "exec",
                name,
                "psql",
                "-X",
                "-qAt",
                "-h",
                "/tmp",
                "-d",
                "gjtest",
                "-U",
                "postgres",
                "-v",
                "ON_ERROR_STOP=1",
                "-c",
                sql,
            ],
            text=True,
            timeout=15,
        )
        return json.loads(row)

    case = Replay()
    try:
        verify_development(case, case, ids)
    except Blocked:
        pass
    else:
        raise AssertionError("latest three unexpectedly accepted historical sources")
    case = Replay()
    _, source, refs = verify_development(case, case, ids, lookup)
    if case.failures or not source or not refs["aiRefs"] or not refs["currentRefs"]:
        raise AssertionError(case.failures or "missing sources")
    wrong = Replay()
    verify_development(wrong, wrong, ids, lambda i: dict(lookup(i), batchRevision=9999))
    if not wrong.failures:
        raise AssertionError("wrong approval revision accepted")
    print(
        "PASS B02/B03 Java DTOs + PG lookup, latest-3 blocked, exact historical sources verified, "
        "wrong revision rejected, assertions=",
        case.count,
    )


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--jdk", required=True, type=Path)
    ap.add_argument("--image", default="postgres:16-alpine")
    ap.add_argument("--runner-image", default="eclipse-temurin:17-jre")
    ap.add_argument(
        "--bench",
        action="store_true",
        help="Include 23 workbook imports and the large duplicate group",
    )
    args = ap.parse_args()
    jdk = args.jdk.resolve(strict=True)
    name = "gjtest-" + secrets.token_hex(8) + "-postgres"
    # The mounted staging directory is scoped to this test. Only the two subtrees below are shared.
    with tempfile.TemporaryDirectory(dir=SERVICE / "target", prefix="gj-pg-") as tmp:
        folder = Path(tmp)
        stage(folder, jdk)
        print("Fresh database", name, "network=none, CPU=3, heap=1024MiB", flush=True)
        base = [
            "docker",
            "run",
            "--rm",
            "--pull",
            "never",
            "--cpus=3",
            "--read-only",
            "--tmpfs",
            "/tmp:rw,size=2g,mode=1777",
            "--shm-size=128m",
            "--entrypoint",
            "/bin/bash",
        ]
        server = base + [
            "--network",
            "none",
            "--name",
            name,
            "-i",
            "--user",
            "postgres",
            args.image,
            "-c",
            SCRIPT,
        ]
        client = base + [
            "--network",
            "container:" + name,
            "--user",
            f"{os.getuid()}:{os.getgid()}",
            "--mount",
            f"type=bind,src={jdk},dst=/jdk,readonly",
            "--mount",
            f"type=bind,src={folder}/classes,dst=/test/classes,readonly",
            "--mount",
            f"type=bind,src={folder}/lib,dst=/test/lib,readonly",
            args.runner_image,
            "-c",
            CLIENT,
            "gjtest",
        ]
        if args.bench:
            client.append("--bench")
        with subprocess.Popen(
            server, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True
        ) as proc:
            try:
                version = proc.stdout.readline().strip()
                if (
                    not version.startswith("postgres (PostgreSQL)")
                    or proc.stdout.readline().strip() != "READY"
                ):
                    print("BLOCKED database readiness")
                    return 3
                print(version, flush=True)
                result = subprocess.run(
                    client, stdout=subprocess.PIPE, timeout=300, text=True, check=False
                )
                rc = result.returncode
                payloads = []
                for line in result.stdout.splitlines():
                    if line.startswith("GJ_DTO "):
                        payloads.append(line[7:])
                    else:
                        print(line)
                if rc == 0:
                    if len(payloads) != 1:
                        raise AssertionError("missing DTOs")
                    reconcile(payloads[0], name)
            finally:
                proc.stdin.close()
                proc.wait(timeout=40)
            return rc or proc.returncode


if __name__ == "__main__":
    sys.exit(main())
