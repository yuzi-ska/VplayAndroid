"""Content and file rules shared by the index and commit-range checks."""

from pathlib import Path, PurePosixPath
import re


SECRET_LABEL = (
    r"(?:[\w.-]*[_.-])?(?:pass(?:word|wd|phrase)|(?:api|access|secret|private|signing)[ _.-]?key"
    r"|(?:access|refresh|auth|session|bearer|github)[ _.-]?token"
    r"|token|secret|client[ _.-]?secret|(?:store|key)[ _.-]?password)"
)
ENV_ASSIGNMENT = re.compile(
    r'^\s*(?:(?:export|ENV|ARG)\s+|@?setx?\s+(?P<cmd_quote>")?|\$env:)'
    r"(?P<key>[a-z_][a-z0-9_]*)\s*(?:=\s*|\s+)(?P<value>.*)$",
    re.IGNORECASE,
)
DOTENV_ASSIGNMENT = re.compile(r"^\s*(?:export\s+)?(?P<key>[\w.-]+)\s*=\s*(?P<value>.*)$")
YAML_ENV = re.compile(r"""^(?P<indent>\s*(?:-\s+)?)['"]?env['"]?\s*:\s*(?P<value>.*)$""")
YAML_ENTRY = re.compile(r"""^\s*['"]?(?P<key>[\w.-]+)['"]?\s*:\s*(?P<value>.*)$""")
ENV_CODE = re.compile(
    r"""(?:\bos\.environ\[['"][\w.-]+['"]\]|\bprocess\.env(?:\.[\w]+|\[['"][\w.-]+['"]\]))"""
    r"\s*=\s*(?P<value>.+)$"
)
GITHUB_ENV_WRITE = re.compile(
    r"""(?P<quote>['"])[a-zA-Z_][\w]*\s*=\s*(?P<value>.*?)\1\s*>>\s*['"]?"""
    r"\$(?:env:)?(?:GITHUB_ENV|\{GITHUB_ENV\})(?![\w])"
)
PRIVATE_KEY = re.compile(r"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----")
SHELL_VAR = (
    r"(?:\$(?:env:)?[a-zA-Z_][\w]*|\$\{[a-zA-Z_][\w]*(?::-)?\}"
    r"|%[a-zA-Z_][\w]*(?::\"=)?%|%%?~[a-zA-Z]+[\d]?)"
)
SHELL_REF = re.compile(SHELL_VAR)
SHELL_PATH = re.compile(rf"{SHELL_VAR}(?:[/\\][\w./\\-]+)?(?::{SHELL_VAR}(?:[/\\][\w./\\-]+)?)*")
ACTION_REF = r"(?:secrets|vars|github|env|inputs|matrix|steps|needs|runner|job|strategy)(?:\.[\w-]+)+"
ACTION_EXPRESSION = re.compile(rf"\$\{{\{{\s*{ACTION_REF}(?:\s*\|\|\s*{ACTION_REF})*\s*\}}\}}")
PLACEHOLDER = re.compile(
    r"(?i)(?:null|none|nil|undefined|redacted|changeme|change_me|replace_me|"
    r"<(?:redacted|placeholder|set[_ -]at[_ -]runtime)>|\$\{\{[ ]*\}\}|[*]{3,})"
)
CONFIG_SUFFIXES = {".cfg", ".conf", ".ini", ".json", ".jsonc", ".properties", ".toml", ".yaml", ".yml"}
ENV_TEMPLATES = {".example", ".sample", ".template"}
WRAPPER_VALUES = {"DEFAULT_JVM_OPTS": '"-Xmx64m" "-Xms64m"', "JAVA_EXE": "java.exe"}


def field_pattern(labels):
    return re.compile(
        rf"""(?<![\w])(?:{labels})['"]?\s*[:=]\s*""",
        re.IGNORECASE,
    )


SECRET_FIELD = field_pattern(SECRET_LABEL)
SECRET_NAME = re.compile(SECRET_LABEL, re.IGNORECASE)


def value_of(raw):
    value = raw.strip()
    if value.startswith("${"):
        return re.split(r"\s+#|\s+//", value, maxsplit=1)[0].strip()
    if value.startswith(("'", '"')):
        quote = value[0]
        match = re.match(rf"{quote}((?:\\.|[^{quote}\\])*){quote}", value)
        if match:
            return match[1]
        return value[1:]
    return re.split(r"\s+#|\s+//|[,;}|]", value, maxsplit=1)[0].strip()


def environment_value(raw):
    value = re.split(r"\s+#|\s+//", raw.strip(), maxsplit=1)[0].removesuffix(";").strip()
    if value.startswith(("'", '"')) and value[-1:] == value[0]:
        inner = value[1:-1]
        # A quoted reference followed by an expression is a real assignment.
        if value[0] not in inner:
            return inner
    return value


def safe_value(value):
    return not value or any(rule.fullmatch(value) for rule in (PLACEHOLDER, ACTION_EXPRESSION, SHELL_REF))


def private_file(path):
    file = PurePosixPath(path.casefold())
    name = file.name
    if (
        name in {"local.properties", "credentials.json", "secrets.json", "id_rsa", "id_ed25519"}
        or file.suffix in {".keystore", ".jks", ".p12", ".pfx"}
        or ".secrets" in file.parts
    ):
        return "local configuration or credential file"
    if (
        name in {".env", ".envrc", "env.txt", "printenv.txt"}
        or name.startswith((".env.", ".envrc.")) or name.endswith(".env")
        or file.with_suffix("").name.endswith(".env")
    ):
        return None if file.suffix in ENV_TEMPLATES else "environment file"
    return None


def content_findings(path, text):
    suffix = PurePosixPath(path).suffix.casefold()
    template = suffix in ENV_TEMPLATES and ".env" in PurePosixPath(path.casefold()).name
    actions = path.startswith(".github/workflows/") and suffix in {".yaml", ".yml"}
    in_env = None
    for number, line in enumerate(text.splitlines(), start=1):
        stripped = line.lstrip()
        if PRIVATE_KEY.search(line):
            yield number, "private key"
        if actions and stripped and not stripped.startswith("#"):
            indent = len(line) - len(stripped)
            match = YAML_ENV.match(line)
            if match:
                in_env = len(match["indent"])
                value = match["value"]
                if value and not value.startswith("#") and not safe_value(environment_value(value)):
                    yield number, "literal workflow environment value"
            elif in_env is not None:
                if indent <= in_env:
                    in_env = None
                elif entry := YAML_ENTRY.match(line):
                    if not safe_value(environment_value(entry["value"])) and not entry["value"].startswith("#"):
                        yield number, "literal workflow environment value"
        command = stripped.removeprefix("run:").lstrip() if actions else line
        assignment = ENV_ASSIGNMENT.match(command)
        if not assignment and template:
            assignment = DOTENV_ASSIGNMENT.match(line)
        if assignment and not assignment["value"].startswith("#"):
            raw = assignment["value"]
            if assignment.groupdict().get("cmd_quote"):
                raw = raw.removesuffix('"')
            value = environment_value(raw)
            built_in = path == "gradlew.bat" and value == WRAPPER_VALUES.get(assignment["key"])
            path_reference = (
                assignment["key"].upper() == "PATH" or path == "gradlew.bat"
            ) and SHELL_PATH.fullmatch(value)
            if not (safe_value(value) or built_in or path_reference):
                yield number, "literal environment value"
        if (assignment := ENV_CODE.search(line)) and assignment["value"].startswith(("'", '"')):
            if not safe_value(environment_value(assignment["value"])):
                yield number, "literal environment value"
        if (assignment := GITHUB_ENV_WRITE.search(line)) and not safe_value(assignment["value"]):
            yield number, "literal workflow environment value"
        if suffix in CONFIG_SUFFIXES and not stripped.startswith(("#", "//", ";")):
            for field in SECRET_FIELD.finditer(line):
                raw = line[field.end():].strip()
                value = value_of(raw)
                if not safe_value(value) and not raw.startswith(("#", "{", "[")):
                    yield number, "credential value"


def local_environment_values(environ):
    values = [
        value for name, value in environ.items()
        if SECRET_NAME.fullmatch(name) or name.startswith("VPLAY_") and name != "VPLAY_PRIVATE_VALUES"
    ]
    for path in (*Path(".").glob(".env*"), Path("local.properties")):
        if not path.is_file() or path.is_symlink() or path.suffix.casefold() in ENV_TEMPLATES:
            continue
        for line in path.read_text(encoding="utf-8-sig", errors="replace").splitlines():
            if assignment := DOTENV_ASSIGNMENT.match(line):
                value = environment_value(assignment["value"])
                if not safe_value(value):
                    values.append(value)
    return tuple({value for value in values if len(value.strip()) >= 6})
