#!/usr/bin/env python3
"""Inventory of the JNI lookups Skiko's native code performs against Java.

Generates the versioned `skiko-jni` profile from a Skiko source checkout and
cross-checks it against the published jar, the native libraries and a
tracing-agent file. Python 3 standard library only; `javap` from the JDK on
PATH is the only external program, and only for the checks.

Scope: the native -> Java direction (FindClass, Get*MethodID, Get*FieldID,
ThrowNew, NewObjectArray, RegisterNatives, ...). Java `native` declarations
are a separate category; they are reported by --check-jar / --check-lib and
never used as a substitute for a lookup.

Nothing is guessed: a lookup whose class, name or descriptor is not a
compile-time literal lands in "unresolved" with a conservative instruction.
"""
import argparse
import hashlib
import json
import platform
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

SCHEMA = 1
REPOSITORY = "https://github.com/JetBrains/skiko"
REPLACES = ["org.jetbrains.skiko", "org.jetbrains.skia"]

# Mirrors the JVM native build of Skiko (createCompileJvmBindingsTask and
# createObjcCompileTask in skiko/buildSrc/.../JvmTasksConfiguration.kt): these
# are the only directories compiled into the skiko JNI library. A directory
# listed there but absent at a given tag is simply skipped.
SOURCE_TREES = (
    ("skiko/src/commonMain/cpp/common", "all"),
    ("skiko/src/jvmMain/cpp/common", "all"),
    ("skiko/src/jvmMain/cpp/include", "all"),
    ("skiko/src/awtMain/cpp/common", "all"),
    ("skiko/src/awtMain/cpp/include", "all"),
    # Linked into the published library as well (same srcDirs list).
    ("skiko/src/jvmTest/cpp", "all"),
    ("skiko/src/awtMain/cpp/linux", "linux"),
    ("skiko/src/awtMain/cpp/windows", "windows"),
    ("skiko/src/awtMain/cpp/macos", "macos"),
    ("skiko/src/awtMain/objectiveC/macos", "macos"),
)
# Native trees that never reach the JVM library: Kotlin/Native and JS/Wasm
# bindings use C interop exports, not JNI.
EXCLUDED_TREES = {
    "skiko/src/nativeJsMain": "Kotlin/Native and JS/Wasm C-interop bindings, not JNI",
    "skiko/src/nativeJsTest": "tests of the Kotlin/Native and JS/Wasm bindings",
    "skiko/src/webMain": "JS/Wasm (emscripten) bindings",
    "skiko/src/nativeMain": "Kotlin/Native",
    "skiko/src/iosMain": "iOS (Kotlin/Native)",
    "skiko/src/uikitMain": "iOS/tvOS UIKit (Kotlin/Native)",
    "skiko/src/tvosMain": "tvOS (Kotlin/Native)",
    "skiko/src/darwinMain": "Kotlin/Native Darwin",
    "skiko/src/macosMain": "Kotlin/Native macOS",
    "skiko/src/linuxMain": "Kotlin/Native Linux",
    "skiko/src/androidMain": "Android",
    "skiko/src/awtMain/cpp/android": "Android",
    "skiko/src/jsMain": "JS",
    "skiko/src/wasmJsMain": "Wasm",
}
NATIVE_SUFFIXES = {".c", ".cc", ".cpp", ".cxx", ".m", ".mm", ".h", ".hh", ".hpp"}
PLATFORMS = ("linux", "macos", "windows")

_TYPES = ("Object", "Boolean", "Byte", "Char", "Short", "Int", "Long", "Float", "Double")
JNI_NEUTRAL = {
    "GetVersion", "IsAssignableFrom", "Throw", "ExceptionOccurred", "ExceptionDescribe", "ExceptionClear",
    "FatalError", "PushLocalFrame", "PopLocalFrame", "NewGlobalRef", "DeleteGlobalRef", "DeleteLocalRef",
    "IsSameObject", "NewLocalRef", "EnsureLocalCapacity", "NewObject", "NewObjectV", "NewObjectA", "IsInstanceOf",
    "NewString", "GetStringLength", "GetStringChars", "ReleaseStringChars", "NewStringUTF", "GetStringUTFLength",
    "GetStringUTFLengthAsLong", "GetStringUTFChars", "ReleaseStringUTFChars", "GetArrayLength",
    "GetObjectArrayElement", "SetObjectArrayElement", "UnregisterNatives", "MonitorEnter", "MonitorExit",
    "GetJavaVM", "GetStringRegion", "GetStringUTFRegion", "GetPrimitiveArrayCritical",
    "ReleasePrimitiveArrayCritical", "GetStringCritical", "ReleaseStringCritical", "NewWeakGlobalRef",
    "DeleteWeakGlobalRef", "ExceptionCheck", "NewDirectByteBuffer", "GetDirectBufferAddress",
    "GetDirectBufferCapacity", "GetObjectRefType", "GetModule", "IsVirtualThread",
    # JavaVM invocation interface
    "DestroyJavaVM", "AttachCurrentThread", "DetachCurrentThread", "GetEnv", "AttachCurrentThreadAsDaemon",
}
for _t in _TYPES + ("Void",):
    for _v in ("", "V", "A"):
        JNI_NEUTRAL.update({f"Call{_t}Method{_v}", f"CallNonvirtual{_t}Method{_v}", f"CallStatic{_t}Method{_v}"})
for _t in _TYPES:
    JNI_NEUTRAL.update({f"Get{_t}Field", f"Set{_t}Field", f"GetStatic{_t}Field", f"SetStatic{_t}Field"})
for _t in _TYPES[1:]:
    JNI_NEUTRAL.update({f"New{_t}Array", f"Get{_t}ArrayElements", f"Release{_t}ArrayElements",
                        f"Get{_t}ArrayRegion", f"Set{_t}ArrayRegion"})
# Functions that name a Java class or member, or that create a dependency on one.
JNI_LOOKUPS = {
    "FindClass", "GetMethodID", "GetStaticMethodID", "GetFieldID", "GetStaticFieldID", "ThrowNew",
    "NewObjectArray", "AllocObject", "RegisterNatives", "DefineClass", "GetObjectClass", "GetSuperclass",
    "FromReflectedMethod", "FromReflectedField", "ToReflectedMethod", "ToReflectedField",
}
JNI_FUNCTIONS = JNI_NEUTRAL | JNI_LOOKUPS

FIELD_DESCRIPTOR = r"\[*(?:[ZBCSIJFD]|L[\w$]+(?:/[\w$]+)*;)"
METHOD_DESCRIPTOR_RE = re.compile(rf"\((?:{FIELD_DESCRIPTOR})*\)(?:{FIELD_DESCRIPTOR}|V)")
FIELD_DESCRIPTOR_RE = re.compile(FIELD_DESCRIPTOR)
CLASS_NAME_RE = re.compile(r"(?:\[+(?:[ZBCSIJFD]|L[\w$]+(?:/[\w$]+)+;)|[A-Za-z_$][\w$]*(?:/[\w$]+)+)")
# What FindClass accepts: a binary name with "/" separators or an array descriptor.
JNI_CLASS_ARGUMENT_RE = re.compile(r"(?:\[+(?:[ZBCSIJFD]|L[\w$]+(?:/[\w$]+)*;)|[A-Za-z_$][\w$]*(?:/[\w$]+)*)")
# Package roots that only ever denote Java classes: a string under one of them
# is a JNI class name regardless of whether this host can load the class.
JAVA_ROOTS = ("java/", "javax/", "jdk/", "sun/", "com/sun/", "com/apple/", "kotlin/", "kotlinx/",
              "org/jetbrains/", "android/", "androidx/", "dalvik/")
JDK_PACKAGES = ("java.", "javax.", "jdk.", "sun.", "com.sun.", "com.apple.")
PRIMITIVES = {"Z": "boolean", "B": "byte", "C": "char", "S": "short", "I": "int", "J": "long", "F": "float",
              "D": "double", "V": "void"}
THROW_NEW_CTOR = ("<init>", "(Ljava/lang/String;)V")
CASTS = {"static_cast", "reinterpret_cast", "const_cast", "dynamic_cast"}
REF_WRAPPERS = {"NewGlobalRef", "NewLocalRef", "NewWeakGlobalRef"}
NOT_A_DECLARATION = {"return", "goto", "delete", "throw", "new", "else", "typename", "using", "case", "break",
                     "continue", "namespace", "typedef", "friend", "template", "operator"}
# Keywords after which `name(...)` is still a call expression.
CALL_PRECEDERS = {"return", "else", "do", "case", "throw", "co_return", "co_yield", "co_await", "new", "delete",
                  "sizeof", "and", "or", "not"}
NOT_A_FUNCTION_NAME = {"__attribute__", "__declspec", "alignas", "decltype", "noexcept", "throw", "if", "for",
                       "while", "switch", "catch", "return", "sizeof", "defined"}
OPEN, CLOSE = {"(": ")", "[": "]", "{": "}"}, {")", "]", "}"}


class InventoryError(Exception):
    pass


# --------------------------------------------------------------------------
# Lexing
# --------------------------------------------------------------------------

class Token:
    __slots__ = ("kind", "value", "path", "line", "cond", "approx")

    def __init__(self, kind, value, path, line, cond=(), approx=False):
        self.kind, self.value, self.path, self.line, self.cond, self.approx = kind, value, path, line, cond, approx

    def site(self):
        return f"{self.path}:{self.line}"

    def __repr__(self):
        return f"{self.kind}:{self.value!r}@{self.line}"


_PUNCT3 = ("<<=", ">>=", "...", "->*")
# `>>` and `<<` stay split so nested template brackets can be matched.
_PUNCT2 = ("::", "->", "==", "!=", "<=", ">=", "&&", "||", "+=", "-=", "*=", "/=", "|=", "&=", "^=", "%=",
           "++", "--", "##")
_STRING_PREFIXES = {"u8", "u", "U", "L", "R", "u8R", "uR", "UR", "LR"}
_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "0": "\0", "\\": "\\", '"': '"', "'": "'", "a": "\a", "b": "\b",
            "f": "\f", "v": "\v", "?": "?"}


def _unescape(raw):
    if "\\" not in raw:
        return raw, False
    out, i, odd = [], 0, False
    while i < len(raw):
        ch = raw[i]
        if ch != "\\" or i + 1 == len(raw):
            out.append(ch)
            i += 1
            continue
        nxt = raw[i + 1]
        if nxt in _ESCAPES:
            out.append(_ESCAPES[nxt])
        else:
            # Numeric and universal escapes never occur in JNI names; keep the
            # spelling and let the caller refuse to trust the literal.
            out.append(ch + nxt)
            odd = True
        i += 2
    return "".join(out), odd


def lex(text, path, base_line=1, cond=()):
    """Tokenize C/C++/Objective-C text; comments and line splices are dropped."""
    tokens, i, n, line = [], 0, len(text), base_line
    while i < n:
        ch = text[i]
        if ch == "\n":
            line += 1
            i += 1
        elif ch in " \t\r\f\v":
            i += 1
        elif ch == "\\" and text.startswith("\\\n", i):
            line += 1
            i += 2
        elif text.startswith("//", i):
            while i < n and text[i] != "\n":
                # A spliced line comment continues on the next physical line.
                if text.startswith("\\\n", i):
                    line += 1
                    i += 1
                i += 1
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            end = n if end < 0 else end + 2
            line += text.count("\n", i, end)
            i = end
        elif ch == '"' or ch == "'":
            start_line, j, buf = line, i + 1, []
            while j < n and text[j] != ch:
                if text[j] == "\\" and j + 1 < n:
                    if text[j + 1] == "\n":
                        line += 1
                    else:
                        buf.append(text[j:j + 2])
                    j += 2
                    continue
                if text[j] == "\n":
                    line += 1
                buf.append(text[j])
                j += 1
            value, odd = _unescape("".join(buf))
            tokens.append(Token("str" if ch == '"' else "chr", value, path, start_line, cond, odd))
            i = j + 1
        elif ch.isalpha() or ch == "_" or ch == "$":
            j = i + 1
            while j < n and (text[j].isalnum() or text[j] in "_$"):
                j += 1
            word = text[i:j]
            if j < n and text[j] == '"' and word in _STRING_PREFIXES:
                if word.endswith("R"):
                    open_paren = text.find("(", j)
                    delim = ")" + text[j + 1:open_paren] + '"'
                    end = text.find(delim, open_paren)
                    end = n if end < 0 else end
                    tokens.append(Token("str", text[open_paren + 1:end], path, line, cond))
                    line += text.count("\n", i, end + len(delim))
                    i = end + len(delim)
                else:
                    i = j  # encoding prefix: the literal itself is lexed next
                continue
            tokens.append(Token("id", word, path, line, cond))
            i = j
        elif ch.isdigit() or (ch == "." and i + 1 < n and text[i + 1].isdigit()):
            j = i + 1
            while j < n and (text[j].isalnum() or text[j] in "._'" or (text[j] in "+-" and text[j - 1] in "eEpP")):
                j += 1
            tokens.append(Token("num", text[i:j], path, line, cond))
            i = j
        else:
            for width in (3, 2):
                piece = text[i:i + width]
                if piece in (_PUNCT3 if width == 3 else _PUNCT2):
                    break
            else:
                piece = ch
            tokens.append(Token("punct", piece, path, line, cond))
            i += len(piece)
    return tokens


class Macro:
    __slots__ = ("name", "params", "body", "site", "variadic")

    def __init__(self, name, params, body, site, variadic=False):
        self.name, self.params, self.body, self.site, self.variadic = name, params, body, site, variadic

    def key(self):
        return (tuple(self.params) if self.params is not None else None,
                tuple((t.kind, t.value) for t in self.body))


class SourceFile:
    def __init__(self, path, platform_name):
        self.path, self.platform = path, platform_name
        self.tokens, self.dead = [], []


_DIRECTIVE_START = re.compile(r"[ \t]*#")


class _Branch:
    __slots__ = ("opens", "closes")

    def __init__(self):
        self.opens, self.closes = [], []


def preprocess(text, path, macros):
    """Lex a file, resolving only what is statically certain about the preprocessor.

    `#if 0` regions are dead. Every other conditional keeps all of its
    branches, because the profile must cover every build configuration. When
    alternative branches each open (or close) a scope, only the first one
    keeps its unbalanced brackets so that the surrounding structure still
    nests; the other tokens of the later branches are still scanned.
    """
    live, dead = [], []
    # Each entry: [is_zero, branch_index, primary_residue, dead_now, cond_text]
    groups, frames = [], [_Branch()]
    line = 1

    def feed(frame, token):
        if token.value in OPEN:
            frame.opens.append(token)
        elif frame.opens and OPEN[frame.opens[-1].value] == token.value:
            frame.opens.pop()
        else:
            frame.closes.append(token)

    def finish_branch():
        frame, group = frames.pop(), groups[-1]
        residue = frame.closes + frame.opens
        if not residue:
            return
        if group[2] is None:
            group[2] = residue
        else:
            for token in residue:
                token.kind = "inert"

    def conditions():
        return tuple(g[4] for g in groups)

    def is_dead():
        return any(g[3] for g in groups)

    pos, n = 0, len(text)
    line_start = True
    chunk_start, chunk_line = 0, 1

    def flush(end):
        nonlocal chunk_start
        if end > chunk_start:
            piece = lex(text[chunk_start:end], path, chunk_line, conditions())
            if is_dead():
                dead.extend(piece)
            else:
                for token in piece:
                    if token.kind == "punct" and (token.value in OPEN or token.value in CLOSE):
                        feed(frames[-1], token)
                live.extend(piece)
        chunk_start = end

    while pos < n:
        ch = text[pos]
        directive = _DIRECTIVE_START.match(text, pos) if line_start else None
        if directive:
            flush(pos)
            # A directive ends at the first newline that is not spliced.
            end = pos
            while True:
                end = text.find("\n", end)
                if end < 0:
                    end = n
                    break
                if text[end - 1] == "\\" or text[end - 2:end] == "\\\r":
                    end += 1
                    continue
                break
            raw, directive_line = text[pos:end], line
            body = lex(raw, path, directive_line)
            line += raw.count("\n")
            pos = end
            chunk_start, chunk_line = pos, line
            if len(body) < 2 or body[0].value != "#":
                continue
            name, rest = body[1].value, body[2:]
            if name in ("if", "ifdef", "ifndef"):
                zero = name == "if" and len(rest) == 1 and rest[0].value == "0"
                spelled = "#" + name + " " + " ".join(t.value for t in rest)
                groups.append([zero, 0, None, zero, spelled])
                frames.append(_Branch())
            elif name in ("elif", "else") and groups:
                finish_branch()
                group = groups[-1]
                group[1] += 1
                # Only a literal `#if 0` is certainly dead; whatever follows it, or
                # follows an unknown condition, is kept.
                group[3] = False
                group[4] = group[4] + " / #" + name + (" " + " ".join(t.value for t in rest) if rest else "")
                frames.append(_Branch())
            elif name == "endif" and groups:
                finish_branch()
                for token in groups.pop()[2] or []:
                    if token.kind == "punct":
                        feed(frames[-1], token)
            elif name == "define" and rest and not is_dead():
                macro_name, params, variadic, index = rest[0].value, None, False, 1
                # Function-like only when "(" touches the name, as the language requires.
                if re.search(r"define\s+" + re.escape(macro_name) + r"\(", raw):
                    params, index = [], 2
                    while index < len(rest) and rest[index].value != ")":
                        if rest[index].value == "...":
                            variadic = True
                            params.append("__VA_ARGS__")
                        elif rest[index].kind == "id":
                            params.append(rest[index].value)
                        index += 1
                    index += 1
                macros.setdefault(macro_name, []).append(
                    Macro(macro_name, params, rest[index:], f"{path}:{directive_line}", variadic))
            elif name == "undef" and rest and not is_dead():
                macros.setdefault(rest[0].value, []).append(
                    Macro(rest[0].value, None, [Token("undef", "", path, directive_line)], f"{path}:{directive_line}"))
            continue
        if ch == "\n":
            line += 1
            line_start = True
            pos += 1
            continue
        if ch in " \t\r":
            pos += 1
            continue
        line_start = False
        # Step over comments and literals so that a "#" inside them is never a directive.
        if text.startswith("/*", pos):
            end = text.find("*/", pos + 2)
            end = n if end < 0 else end + 2
            line += text.count("\n", pos, end)
            pos = end
        elif text.startswith("//", pos):
            end = pos
            while True:
                end = text.find("\n", end)
                if end < 0:
                    end = n
                    break
                if text[end - 1] == "\\":
                    line += 1
                    end += 1
                    continue
                break
            pos = end
        elif ch == "R" and text.startswith('R"', pos) and (pos == 0 or not (text[pos - 1].isalnum() or text[pos - 1] == "_")):
            open_paren = text.find("(", pos)
            delimiter = ")" + text[pos + 2:open_paren] + '"'
            end = text.find(delimiter, open_paren) if open_paren >= 0 else -1
            end = n if end < 0 else end + len(delimiter)
            line += text.count("\n", pos, end)
            pos = end
        elif ch == '"' or (ch == "'" and not (pos and text[pos - 1].isalnum())):
            j = pos + 1
            while j < n and text[j] != ch and text[j] != "\n":
                if text[j] == "\\" and j + 1 < n:
                    if text[j + 1] == "\n":
                        line += 1
                    j += 1
                j += 1
            pos = j + 1 if j < n and text[j] == ch else j
        else:
            pos += 1
    flush(n)
    return live, dead


def usable_macros(macros):
    """Macros with exactly one definition; the rest are reported at their uses."""
    usable, conflicting = {}, {}
    for name, definitions in macros.items():
        keys = {d.key() for d in definitions}
        if len(keys) == 1 and not any(t.kind == "undef" for t in definitions[0].body):
            usable[name] = definitions[0]
        elif any(t.kind == "str" or t.value in JNI_LOOKUPS for d in definitions for t in d.body):
            conflicting[name] = definitions
    return usable, conflicting


def _split_args(tokens):
    """Split a parenthesised argument token list on top-level commas."""
    args, current, depth, angle = [], [], 0, 0
    for index, token in enumerate(tokens):
        value = token.value if token.kind == "punct" else None
        if value in OPEN:
            depth += 1
        elif value in CLOSE:
            depth -= 1
        elif value == "<" and index and tokens[index - 1].value in CASTS:
            angle += 1
        elif value == ">" and angle:
            angle -= 1
        if value == "," and depth == 0 and angle == 0:
            args.append(current)
            current = []
        else:
            current.append(token)
    if current or args:
        args.append(current)
    return args


def _match_forward(tokens, index):
    depth = 0
    for j in range(index, len(tokens)):
        token = tokens[j]
        if token.kind != "punct":
            continue
        if token.value in OPEN:
            depth += 1
        elif token.value in CLOSE:
            depth -= 1
            if depth == 0:
                return j
    return None


def expand_macros(tokens, macros, depth=0, active=frozenset()):
    out, i = [], 0
    while i < len(tokens):
        token = tokens[i]
        macro = macros.get(token.value) if token.kind == "id" else None
        if macro is None or token.value in active or depth > 16:
            out.append(token)
            i += 1
            continue
        if macro.params is None:
            body = [Token(t.kind, t.value, token.path, token.line, token.cond, t.approx) for t in macro.body]
            out.extend(expand_macros(body, macros, depth + 1, active | {macro.name}))
            i += 1
            continue
        if i + 1 >= len(tokens) or tokens[i + 1].value != "(":
            out.append(token)
            i += 1
            continue
        end = _match_forward(tokens, i + 1)
        if end is None:
            out.append(token)
            i += 1
            continue
        args = _split_args(tokens[i + 2:end])
        if macro.variadic and len(args) >= len(macro.params):
            head, tail = args[:len(macro.params) - 1], args[len(macro.params) - 1:]
            joined = []
            for position, arg in enumerate(tail):
                if position:
                    joined.append(Token("punct", ",", token.path, token.line, token.cond))
                joined.extend(arg)
            args = head + [joined]
        bound = dict(zip(macro.params, args))
        body, j = [], 0
        while j < len(macro.body):
            part = macro.body[j]
            if part.value == "#" and j + 1 < len(macro.body) and macro.body[j + 1].value in bound:
                arg = bound[macro.body[j + 1].value]
                # Exact only for a single token; anything longer depends on spacing.
                body.append(Token("str", "".join(t.value for t in arg), token.path, token.line, token.cond,
                                  approx=len(arg) != 1 or arg[0].kind != "id"))
                j += 2
                continue
            if part.kind == "id" and part.value in bound:
                body.extend(Token(t.kind, t.value, token.path, token.line, token.cond, t.approx)
                            for t in bound[part.value])
            else:
                body.append(Token(part.kind, part.value, token.path, token.line, token.cond, part.approx))
            j += 1
        pasted = []
        for part in body:
            if len(pasted) >= 2 and pasted[-1].value == "##":
                pasted.pop()
                left = pasted.pop()
                pasted.append(Token("id", left.value + part.value, token.path, token.line, token.cond))
            else:
                pasted.append(part)
        out.extend(expand_macros(pasted, macros, depth + 1, active | {macro.name}))
        i = end + 1
    return out


def merge_strings(tokens):
    """Adjacent literals are one literal, unless a preprocessor branch separates them."""
    out = []
    for token in tokens:
        if token.kind == "str" and out and out[-1].kind == "str" and out[-1].cond == token.cond:
            previous = out[-1]
            out[-1] = Token("str", previous.value + token.value, previous.path, previous.line, previous.cond,
                            previous.approx or token.approx)
        else:
            out.append(token)
    return out


# --------------------------------------------------------------------------
# Structure: namespaces, functions, parameters
# --------------------------------------------------------------------------

class Function:
    def __init__(self, name, namespace, params, body, source, token):
        self.name, self.namespace, self.params = name, namespace, params
        self.body, self.source, self.token = body, source, token
        self.qualified = "::".join(namespace + (name,)) if name else None


def bracket_pairs(tokens):
    pairs, stack = {}, []
    for index, token in enumerate(tokens):
        if token.kind != "punct":
            continue
        if token.value in OPEN:
            stack.append(index)
        elif token.value in CLOSE:
            # Tolerate imbalance left over from unusual preprocessor use.
            while stack and OPEN[tokens[stack[-1]].value] != token.value:
                stack.pop()
            if stack:
                opened = stack.pop()
                pairs[opened] = index
                pairs[index] = opened
    return pairs


def parameter_names(tokens):
    names = []
    for chunk in _split_args(tokens):
        depth, name = 0, None
        for token in chunk:
            if token.kind == "punct" and token.value in OPEN:
                depth += 1
            elif token.kind == "punct" and token.value in CLOSE:
                depth -= 1
            elif token.kind == "punct" and token.value == "=" and depth == 0:
                break
            elif token.kind == "id" and depth == 0:
                name = token.value
        names.append(name)
    return names


def parse_structure(source):
    """Function bodies with their parameters, namespace-level initialisers and
    the names declared at namespace level."""
    tokens = source.tokens
    pairs = bracket_pairs(tokens)
    functions, initializers, declared = [], [], set()

    def declaration(start, end, namespace):
        head, depth, assigned = [], 0, None
        for index in range(start, end):
            token = tokens[index]
            if token.kind == "punct" and token.value in OPEN:
                depth += 1
            elif token.kind == "punct" and token.value in CLOSE:
                depth -= 1
            elif token.kind == "punct" and token.value == "=" and depth == 0 and assigned is None:
                assigned = index
            if assigned is None and depth == 0:
                head.append(token)
        if assigned is None and any(t.kind == "punct" and t.value == "(" for t in tokens[start:end]):
            return  # function prototype
        names = [t for t in head if t.kind == "id"]
        if names:
            declared.add("::".join(namespace + (names[-1].value,)))
        if assigned is not None:
            initializers.append((start, end, namespace))

    def scope(start, end, namespace):
        head, i = start, start
        while i < end:
            token = tokens[i]
            value = token.value if token.kind == "punct" else None
            if value == ";":
                declaration(head, i, namespace)
                head = i + 1
            elif value in ("(", "["):
                i = pairs.get(i, i)
            elif value == "}":
                head = i + 1
            elif value == "@" and i + 1 < end and tokens[i + 1].value == "end":
                # Objective-C closes @interface/@implementation without a brace or semicolon.
                i += 1
                head = i + 1
            elif value == "{":
                close = pairs.get(i, end)
                header = tokens[head:i]
                words = [t.value for t in header if t.kind == "id"]
                has_paren = any(t.kind == "punct" and t.value == "(" for t in header)
                if "namespace" in words and not has_paren:
                    names = tuple(w for w in words[words.index("namespace") + 1:] if w != "inline")
                    scope(i + 1, close, namespace + names)
                elif len(header) >= 2 and header[-2].value == "extern" and header[-1].kind == "str":
                    scope(i + 1, close, namespace)  # extern "C" { ... }
                elif {"class", "struct", "union"} & set(words) and "enum" not in words and not has_paren:
                    position = max(words.index(k) for k in ("class", "struct", "union") if k in words)
                    name = words[position + 1] if position + 1 < len(words) else "<anonymous>"
                    scope(i + 1, close, namespace + (name,))
                else:
                    name, params, name_token, k = None, [], token, head
                    while k < i:
                        candidate = tokens[k]
                        if candidate.kind == "punct" and candidate.value == "(":
                            previous = tokens[k - 1] if k > head else None
                            if previous is not None and previous.kind == "id" and previous.value not in NOT_A_FUNCTION_NAME:
                                parts, back = [previous.value], k - 2
                                while back - 1 >= head and tokens[back].value == "::" and tokens[back - 1].kind == "id":
                                    parts.insert(0, tokens[back - 1].value)
                                    back -= 2
                                name, name_token = parts, previous
                                params = parameter_names(tokens[k + 1:pairs.get(k, k)])
                                break
                            k = pairs.get(k, k)
                        k += 1
                    function_namespace = namespace
                    if name:
                        function_namespace, name = namespace + tuple(name[:-1]), name[-1]
                    functions.append(Function(name, function_namespace, params, (i + 1, close), source, name_token))
                i = close
                head = i + 1
            i += 1
        declaration(head, end, namespace) if head < end else None

    scope(0, len(tokens), ())
    return functions, initializers, declared


# --------------------------------------------------------------------------
# JNI name mangling (JNI specification, "Resolving Native Method Names")
# --------------------------------------------------------------------------

def mangle(text):
    out = []
    for ch in text:
        if ch == "/":
            out.append("_")
        elif ch == "_":
            out.append("_1")
        elif ch == ";":
            out.append("_2")
        elif ch == "[":
            out.append("_3")
        elif ch.isascii() and ch.isalnum():
            out.append(ch)
        else:
            out.append("_0%04x" % ord(ch))
    return "".join(out)


def native_symbols(class_name, method, descriptor):
    """Short and overloaded (long) symbol of a native method."""
    short = "Java_" + mangle(class_name.replace(".", "/")) + "_" + mangle(method)
    return short, short + "__" + mangle(descriptor[1:descriptor.index(")")])


def demangle_class(symbol):
    """Class of a `Java_` symbol. Used only to word a conservative instruction;
    a proof always goes through the jar's own native declarations."""
    body, parts, current, i = symbol[len("Java_"):], [], [], 0
    while i < len(body):
        if body[i] != "_":
            current.append(body[i])
            i += 1
        elif body[i + 1:i + 2] in ("1", "2", "3"):
            current.append({"1": "_", "2": ";", "3": "["}[body[i + 1]])
            i += 2
        elif body[i + 1:i + 2] == "0" and len(body) >= i + 6:
            current.append(chr(int(body[i + 2:i + 6], 16)))
            i += 6
        elif body[i + 1:i + 2] == "_" and body[i + 2:i + 3] not in ("0", "1", "2", "3"):
            break  # "__" starts the argument signature of an overloaded native
        else:
            parts.append("".join(current))
            current = []
            i += 1
    return ".".join(parts) if parts else None


def type_name(jni_name):
    """`java/lang/String` or `[Ljava/lang/String;` -> profile type spelling."""
    depth = len(jni_name) - len(jni_name.lstrip("["))
    core = jni_name[depth:]
    if depth:
        core = PRIMITIVES[core] if core in PRIMITIVES else core[1:-1]
    return core.replace("/", ".") + "[]" * depth


# --------------------------------------------------------------------------
# Analysis
# --------------------------------------------------------------------------
#
# Values an expression can have:
#   ("str", text)                 a string literal
#   ("class", jni_name)           a class named by a literal
#   ("param", index)              parameter of the enclosing function
#   ("classof", value)            FindClass(<parameter>)
#   ("objclass", value, site)     GetObjectClass(<parameter>)
#   ("null",)                     nullptr / NULL / 0
#   ("unknown", reason)           everything else; never turned into a name

def _has_param(value):
    return value is not None and (value[0] == "param" or (value[0] in ("classof", "objclass") and _has_param(value[1])))


def _unknown(value):
    return value[1] if value[0] == "unknown" else f"unexpected {value[0]} value"


class Analyzer:
    def __init__(self, sources, conflicting_macros=None, natives=None):
        self.sources = sources
        self.conflicting = conflicting_macros or {}
        # symbol -> (class, method, descriptor, is_static, class_is_final); None without a jar
        self.natives = natives
        self.functions, self.initializers, self.declared = [], [], set()
        for source in sources:
            functions, initializers, declared = parse_structure(source)
            self.functions.extend(functions)
            self.initializers.extend((source,) + item for item in initializers)
            self.declared |= declared
        self.by_name = {}
        for function in self.functions:
            if function.name:
                self.by_name.setdefault(function.name, []).append(function)
        self.pairs = {id(source): bracket_pairs(source.tokens) for source in sources}
        self.env_names = set()
        for source in sources:
            tokens = source.tokens
            for index, token in enumerate(tokens):
                if token.kind == "id" and token.value == "JNIEnv":
                    j = index + 1
                    while j < len(tokens) and tokens[j].value in ("*", "&", "const"):
                        j += 1
                    if j > index + 1 and j < len(tokens) and tokens[j].kind == "id":
                        self.env_names.add(tokens[j].value)
        self.globals, self.summaries = {}, {}
        self.next_globals, self.next_summaries = {}, {}
        self.reset_output()

    def reset_output(self):
        self.types, self.unresolved, self.consumed = {}, {}, set()
        self.called, self.unclassified, self.register_natives = set(), [], []
        self.conditional = []
        self.native_definitions = []

    # ---- results -------------------------------------------------------

    def _type(self, jni_name, platform_name):
        entry = self.types.setdefault(type_name(jni_name),
                                      {"platforms": set(), "evidence": set(), "methods": {}, "fields": {}})
        entry["platforms"].add(platform_name)
        return entry

    def add_type(self, jni_name, platform_name, sites):
        self._type(jni_name, platform_name)["evidence"].update(sites)

    def add_member(self, kind, jni_name, name, descriptor, static, platform_name, sites):
        table = self._type(jni_name, platform_name)["methods" if kind == "method" else "fields"]
        table.setdefault((name, descriptor, static), set()).update(sites)
        self.consumed.update((jni_name, name, descriptor))

    def add_unresolved(self, site, reason, keep):
        for target in keep or REPLACES:
            self.unresolved[(site, reason, f"keep all declared members of {target}")] = None

    def summary(self, function):
        return self.next_summaries.setdefault(id(function), {"returns": set(), "lookups": {}})

    # ---- evaluation ----------------------------------------------------

    def resolve_global(self, parts, namespace):
        name = "::".join(parts)
        for depth in range(len(namespace), -1, -1):
            candidate = "::".join(namespace[:depth] + (name,))
            if candidate in self.globals or candidate in self.declared:
                return candidate
        return "::".join(namespace + (name,)) if len(parts) == 1 else name

    def class_argument(self, tokens, context):
        value = self.evaluate(tokens, context)
        if value[0] == "str":
            if JNI_CLASS_ARGUMENT_RE.fullmatch(value[1]):
                return ("class", value[1])
            return ("unknown", f"{value[1]!r} is not a JNI class name")
        if _has_param(value):
            return ("classof", value)
        return ("unknown", "class name: " + _unknown(value))

    def evaluate(self, tokens, context):
        tokens = list(tokens)
        while tokens:
            last, pairs, first = len(tokens) - 1, bracket_pairs(tokens), tokens[0]
            if first.value == "this" and last >= 2 and tokens[1].value == "->":
                tokens = tokens[2:]
            elif first.value == "(" and pairs.get(0) == last:
                tokens = tokens[1:last]
            elif first.kind == "id" and first.value in CASTS and last > 3 and tokens[1].value == "<":
                depth, j = 0, 1
                while j <= last:
                    depth += (tokens[j].value == "<") - (tokens[j].value == ">")
                    if depth == 0:
                        break
                    j += 1
                if j + 1 < last and tokens[j + 1].value == "(" and pairs.get(j + 1) == last:
                    tokens = tokens[j + 2:last]
                else:
                    break
            elif (first.value == "(" and 0 < pairs.get(0, 0) < last
                  and all(t.kind == "id" or t.value in ("::", "*", "&") for t in tokens[1:pairs[0]])
                  and tokens[pairs[0] + 1].value not in ("->", ".", "::", "(")):
                tokens = tokens[pairs[0] + 1:]  # C-style cast
            elif (first.kind == "id" and first.value in ("jclass", "jobject", "jstring", "jthrowable")
                  and last > 1 and tokens[1].value == "(" and pairs.get(1) == last):
                tokens = tokens[2:last]
            else:
                break
        if not tokens:
            return ("unknown", "empty expression")
        if all(t.kind == "str" for t in tokens):
            if len(tokens) > 1:
                return ("unknown", "the string literal depends on a preprocessor branch")
            if tokens[0].approx:
                return ("unknown", "the string literal comes from macro stringification or an unusual escape")
            return ("str", tokens[0].value)
        if len(tokens) == 1 and tokens[0].value in ("nullptr", "NULL", "0", "nil"):
            return ("null",)
        if tokens[0].kind == "id" and tokens[-1].kind == "id" and all(
                (t.kind == "id") == (position % 2 == 0) and (t.kind == "id" or t.value == "::")
                for position, t in enumerate(tokens)):
            parts = tuple(t.value for t in tokens if t.kind == "id")
            spelled = "::".join(parts)
            if len(parts) == 1:
                if parts[0] in self.conflicting:
                    return ("unknown", f"macro {spelled} has conflicting definitions")
                if parts[0] in context["locals"]:
                    return context["locals"][parts[0]]
                function = context["function"]
                if function is not None and parts[0] in function.params:
                    return ("param", function.params.index(parts[0]))
            values = self.globals.get(self.resolve_global(parts, context["namespace"]), set())
            if len(values) == 1:
                return next(iter(values))
            if len(values) > 1:
                return ("unknown", f"{spelled} is assigned several values: "
                        + ", ".join(sorted(v[1] for v in values)))
            return ("unknown", f"{spelled} is not bound to a literal")
        last, pairs = len(tokens) - 1, bracket_pairs(tokens)
        if tokens[last].value == ")" and pairs.get(last, 0) >= 1 and tokens[pairs[last] - 1].kind == "id":
            open_index = pairs[last]
            callee = tokens[open_index - 1]
            args = _split_args(tokens[open_index + 1:last])
            if open_index >= 2 and tokens[open_index - 2].value in ("->", "."):
                receiver = tokens[:open_index - 2]
                if len(receiver) == 4 and [t.value for t in receiver[:2]] == ["(", "*"] and receiver[3].value == ")":
                    args = args[1:]  # the C calling style passes env again
                if callee.value in REF_WRAPPERS and args:
                    return self.evaluate(args[0], context)
                if callee.value == "FindClass" and args:
                    return self.class_argument(args[0], context)
                if callee.value == "GetObjectClass" and args:
                    value = self.evaluate(args[0], context)
                    if value[0] == "param":
                        return ("objclass", value, callee.site())
                    return ("unknown", "GetObjectClass of an object whose class is not statically known")
                return ("unknown", f"result of {callee.value}()")
            parts, back = [callee.value], open_index - 2
            while back >= 1 and tokens[back].value == "::" and tokens[back - 1].kind == "id":
                parts.insert(0, tokens[back - 1].value)
                back -= 2
            if back == -1:
                values = set()
                for function in self.candidates(tuple(parts), context["namespace"], len(args)):
                    summary = self.summaries.get(id(function))
                    if summary:
                        values |= {self.substitute(value, args, context) for value in summary["returns"]}
                if len(values) == 1:
                    return next(iter(values))
                if values:
                    return ("unknown", f"{callee.value}() can return several values")
            return ("unknown", f"result of {callee.value}()")
        return ("unknown", "not a literal: " + " ".join(t.value for t in tokens)[:60])

    def substitute(self, value, args, context):
        """Replace a helper's parameters by the arguments of one call."""
        if value is None:
            return None
        if value[0] == "param":
            if value[1] < len(args):
                return self.evaluate(args[value[1]], context)
            return ("unknown", "the call passes fewer arguments than the helper uses")
        if value[0] == "classof":
            inner = self.substitute(value[1], args, context)
            if inner[0] == "str":
                return ("class", inner[1]) if JNI_CLASS_ARGUMENT_RE.fullmatch(inner[1]) else \
                    ("unknown", f"{inner[1]!r} is not a JNI class name")
            return ("classof", inner) if _has_param(inner) else ("unknown", "class name: " + _unknown(inner))
        if value[0] == "objclass":
            inner = self.substitute(value[1], args, context)
            if inner[0] == "param":
                return ("objclass", inner, value[2])
            return ("unknown", "GetObjectClass of an object whose class is not statically known")
        return value

    def candidates(self, parts, namespace, arity):
        found = self.by_name.get(parts[-1], [])
        if not found:
            return found
        qualified = []
        for depth in range(len(namespace), -1, -1):
            wanted = "::".join(namespace[:depth] + parts)
            qualified = [f for f in found if f.qualified == wanted]
            if qualified:
                break
        if not qualified and len(parts) == 1:
            # File-local helpers and class members are called without their scope.
            qualified = found
        return [f for f in qualified if len(f.params) == arity] or qualified

    # ---- lookups -------------------------------------------------------

    def record(self, kind, class_value, name_value, sig_value, sites, context, emit):
        """Register one lookup; one that depends on parameters joins the helper's summary."""
        function, platform_name, site = context["function"], context["platform"], sites[-1]
        type_sites = sites
        if any(_has_param(v) for v in (class_value, name_value, sig_value)):
            receiver = (function is not None and function.name and function.name.startswith("Java_")
                        and class_value[0] == "objclass" and not _has_param(name_value) and not _has_param(sig_value))
            if receiver:
                type_sites = [class_value[2], function.token.site()]
                class_value = self.receiver_class(function, class_value[1][1], site, emit)
                if class_value is None:
                    return
                sites = sites + [function.token.site()]
            elif function is None:
                if emit:
                    self.add_unresolved(site, f"{kind} lookup depends on a parameter outside a function body", None)
                return
            else:
                self.summary(function)["lookups"][(kind, class_value, name_value, sig_value, tuple(sites))] = None
                return
        if not emit:
            return
        if class_value[0] != "class":
            self.add_unresolved(site, f"{kind} lookup: the class is not statically known ({_unknown(class_value)})",
                                None)
            return
        jni_class = class_value[1]
        keep = [type_name(jni_class)]
        self.consumed.add(jni_class)
        if kind == "class":
            self.add_type(jni_class, platform_name, type_sites)
        elif kind == "array":
            self.add_type("[" + (jni_class if jni_class.startswith("[") else f"L{jni_class};"), platform_name, sites)
        elif kind == "throw":
            self.add_member("method", jni_class, *THROW_NEW_CTOR, False, platform_name, sites)
        else:
            for label, value in (("name", name_value), ("descriptor", sig_value)):
                if value[0] != "str":
                    self.add_unresolved(site, f"{kind} lookup: the {label} is not a literal ({_unknown(value)})", keep)
                    return
            member = "field" if "field" in kind else "method"
            pattern = FIELD_DESCRIPTOR_RE if member == "field" else METHOD_DESCRIPTOR_RE
            if not pattern.fullmatch(sig_value[1]):
                self.add_unresolved(site, f"{kind} lookup: {sig_value[1]!r} is not a {member} descriptor", keep)
                return
            if type_sites is not sites:
                self.add_type(jni_class, platform_name, type_sites)
            self.add_member(member, jni_class, name_value[1], sig_value[1], kind.startswith("static"),
                            platform_name, sites)

    def receiver_class(self, function, index, site, emit):
        """Class of the object a `Java_` function was called on. JNI passes the
        receiver as the second argument; only the jar can say which class
        declares the native method and whether a subclass could be the receiver."""
        symbol = function.name
        guess = demangle_class(symbol)
        problem, keep = None, [guess] if guess else None
        native = (self.natives or {}).get(symbol)
        if index != 1:
            problem, keep = f"argument {index} is a Java object whose runtime class is not statically known", None
        elif native is None:
            problem = "no jar was given to prove which class declares that native method" if self.natives is None \
                else "the jar declares no such native method"
        elif native[3]:
            problem, keep = "the native method is static, so its second argument is a java.lang.Class", [native[0]]
        elif not native[4]:
            problem, keep = "the declaring class is not final, so the receiver may be a subclass", [native[0]]
        if problem:
            if emit:
                self.add_unresolved(site, f"GetObjectClass in {symbol}: {problem}", keep)
            return None
        return ("class", native[0].replace(".", "/"))

    def jni_call(self, name, args, token, context, emit):
        sites = [token.site()]
        if emit and token.cond:
            self.conditional.append(f"{token.site()} {name} under {' && '.join(token.cond)}")
        values = [self.evaluate(arg, context) for arg in args] + [("unknown", "missing argument")] * 3
        if name == "FindClass":
            self.record("class", self.class_argument(args[0], context) if args else values[0], None, None,
                        sites, context, emit)
        elif name in ("GetMethodID", "GetStaticMethodID", "GetFieldID", "GetStaticFieldID"):
            kind = ("static " if "Static" in name else "") + ("field" if "Field" in name else "method")
            self.record(kind, values[0], values[1], values[2], sites, context, emit)
        elif name == "ThrowNew":
            self.record("throw", values[0], None, None, sites, context, emit)
        elif name == "NewObjectArray":
            self.record("array", values[1], None, None, sites, context, emit)
        elif name == "AllocObject":
            self.record("class", values[0], None, None, sites, context, emit)
        elif name == "RegisterNatives":
            if emit:
                self.register_natives.append(token.site())
                keep = [type_name(values[0][1])] if values[0][0] == "class" else None
                self.add_unresolved(token.site(), "RegisterNatives binds native methods at run time; its method "
                                    "table is not analysed", keep)
        elif name in ("DefineClass", "FromReflectedMethod", "FromReflectedField", "ToReflectedMethod",
                      "ToReflectedField") and emit:
            self.add_unresolved(token.site(), f"{name} reaches Java members that native code does not name", None)
        # GetObjectClass and GetSuperclass matter only through the lookups that use their result.

    def analyze_range(self, source, start, end, function, namespace, emit):
        tokens = source.tokens
        context = {"function": function, "namespace": namespace, "locals": {}, "platform": source.platform}
        pairs = self.pairs[id(source)]
        statement_start, depth = start, 0
        for i in range(start, end + 1):
            token = tokens[i] if i < end else None
            value = token.value if token is not None and token.kind == "punct" else None
            if value in ("(", "["):
                depth += 1
            elif value in (")", "]"):
                depth -= 1
            if token is None or (value in (";", "{", "}") and depth <= 0):
                if i > statement_start:
                    self.statement(source, statement_start, i, pairs, context, emit)
                statement_start, depth = i + 1, 0

    def statement(self, source, start, end, pairs, context, emit):
        tokens = source.tokens
        function = context["function"]
        # 1. JNI calls and calls of helpers. Each reads only earlier bindings.
        for i in range(start, end):
            token = tokens[i]
            if token.kind != "id":
                continue
            if emit and token.value in self.conflicting:
                self.add_unresolved(token.site(), f"macro {token.value} has conflicting definitions that contain "
                                    "strings or JNI lookups; it is not expanded", None)
            if i + 1 >= end or tokens[i + 1].kind != "punct" or tokens[i + 1].value != "(" or (i + 1) not in pairs:
                continue
            close = pairs[i + 1]
            args = _split_args(tokens[i + 2:close])
            member_call = i > start and tokens[i - 1].value in ("->", ".")
            if member_call and token.value in JNI_FUNCTIONS:
                if i - 5 >= start and [t.value for t in tokens[i - 5:i - 1]][::3] == ["(", ")"] \
                        and tokens[i - 4].value == "*":
                    args = args[1:]
                if token.value in JNI_LOOKUPS:
                    self.consumed.update(t.value for t in tokens[i + 2:close] if t.kind == "str")
                    self.jni_call(token.value, args, token, context, emit)
            elif member_call:
                if emit and i - 2 >= start and tokens[i - 2].kind == "id" and tokens[i - 2].value in self.env_names \
                        and tokens[i - 1].value == "->" and (i - 3 < start or tokens[i - 3].value not in ("->", ".", "::")):
                    self.unclassified.append((token.site(), token.value))
            else:
                parts, back = [token.value], i - 1
                while back - 1 >= start and tokens[back].value == "::" and tokens[back - 1].kind == "id":
                    parts.insert(0, tokens[back - 1].value)
                    back -= 2
                if back >= start and tokens[back].kind == "id" and tokens[back].value not in CALL_PRECEDERS:
                    continue  # `type name(parameters)` declares the helper, it does not call it
                for callee in self.candidates(tuple(parts), context["namespace"], len(args)):
                    summary = self.summaries.get(id(callee))
                    if callee is function or not summary or not summary["lookups"]:
                        continue
                    self.called.add(id(callee))
                    self.consumed.update(t.value for t in tokens[i + 2:close] if t.kind == "str")
                    for kind, class_value, name_value, sig_value, sites in summary["lookups"]:
                        self.record(kind, self.substitute(class_value, args, context),
                                    self.substitute(name_value, args, context),
                                    self.substitute(sig_value, args, context),
                                    list(sites) + [token.site()], context, emit)
        # 2. `return <expr>` feeds the helper summary.
        if function is not None and tokens[start].value == "return" and end > start + 1:
            value = self.evaluate(tokens[start + 1:end], context)
            if value[0] in ("class", "str") or _has_param(value):
                self.summary(function)["returns"].add(value)
        # 3. Bindings.
        depth, equals = 0, []
        for i in range(start, end):
            token = tokens[i]
            if token.kind != "punct":
                continue
            if token.value in OPEN:
                depth += 1
            elif token.value in CLOSE:
                depth -= 1
            elif token.value == "=" and depth == 0:
                equals.append(i)
        if equals:
            value = self.evaluate(tokens[equals[-1] + 1:end], context)
            previous = start
            for position in equals:
                target_end = position
                if tokens[target_end - 1].value == "]" and (target_end - 1) in pairs:
                    target_end = pairs[target_end - 1]
                parts, back = [], target_end - 1
                while back >= previous and tokens[back].kind == "id":
                    parts.insert(0, tokens[back].value)
                    if back - 1 >= previous and tokens[back - 1].value in ("::", "->", "."):
                        back -= 2
                    else:
                        back -= 1
                        break
                if parts:
                    declares = back >= previous and (tokens[back].kind == "id" or tokens[back].value in ("*", "&", ">"))
                    self.bind(tuple(parts), value, declares, context)
                previous = position + 1
        elif function is None:
            return
        elif (end - start >= 2 and tokens[end - 1].kind == "id" and tokens[start].value not in NOT_A_DECLARATION
              and all(t.kind == "id" or t.value in ("*", "&", "::", "<", ">") for t in tokens[start:end])):
            # `jclass cls;` shadows a namespace variable until it is assigned.
            context["locals"][tokens[end - 1].value] = ("unknown", "declared without an initializer")
        elif (end - start >= 5 and tokens[end - 1].value in (")", "}") and (end - 1) in pairs
              and pairs[end - 1] - 1 > start and tokens[pairs[end - 1] - 1].kind == "id"
              and "jclass" in [t.value for t in tokens[start:pairs[end - 1] - 1]]
              and all(t.kind == "id" or t.value in ("*", "&") for t in tokens[start:pairs[end - 1]])):
            # `jclass cls(env->FindClass("..."))` and the brace form.
            name_index = pairs[end - 1] - 1
            context["locals"][tokens[name_index].value] = self.evaluate(tokens[name_index + 2:end - 1], context)

    def bind(self, parts, value, declares, context):
        local = len(parts) == 1 and (parts[0] in context["locals"] or (declares and context["function"] is not None))
        if local or (_has_param(value) and len(parts) == 1):
            # Parameter-derived values mean something only inside their function.
            context["locals"][parts[0]] = value
            return
        if parts[0] == "this":
            parts = parts[1:]
        if parts and value[0] in ("class", "str", "unknown"):
            self.next_globals.setdefault(self.resolve_global(parts, context["namespace"]), set()).add(value)

    def run_pass(self, emit):
        self.next_globals, self.next_summaries = {}, {}
        if emit:
            self.reset_output()
        for source in self.sources:
            covered = []
            for function in self.functions:
                if function.source is source:
                    covered.append(function.body)
                    self.analyze_range(source, function.body[0], function.body[1], function, function.namespace, emit)
                    if emit and function.name and function.name.startswith("Java_"):
                        self.native_definitions.append((function.name, function.token.site(), source.platform))
            for owner, start, end, namespace in self.initializers:
                if owner is source:
                    covered.append((start, end))
                    self.analyze_range(source, start, end, None, namespace, emit)
            # Whatever the structure pass did not classify is still scanned.
            position = 0
            for start, end in sorted(covered):
                if start > position:
                    self.analyze_range(source, position, start, None, (), emit)
                position = max(position, end)
            if position < len(source.tokens):
                self.analyze_range(source, position, len(source.tokens), None, (), emit)

    def run(self):
        for _ in range(16):
            self.run_pass(emit=False)
            stable = (self.next_globals == self.globals and
                      {k: (v["returns"], set(v["lookups"])) for k, v in self.next_summaries.items()} ==
                      {k: (v["returns"], set(v["lookups"])) for k, v in self.summaries.items()})
            self.globals, self.summaries = self.next_globals, self.next_summaries
            if stable:
                break
        else:
            raise InventoryError("binding analysis did not converge")
        self.run_pass(emit=True)
        for function in self.functions:
            summary = self.summaries.get(id(function))
            if not summary or not summary["lookups"] or id(function) in self.called:
                continue
            exported = function.name.startswith("Java_")
            for kind, class_value, _, _, sites in summary["lookups"]:
                keep = [type_name(class_value[1])] if class_value[0] == "class" else None
                reason = (f"{kind} lookup in {function.name}() depends on an argument passed from Java" if exported
                          else f"{kind} lookup: helper {function.name}() takes it from a parameter and has no call "
                               "site in the scanned trees")
                self.add_unresolved(sites[0], reason, keep)
        self.stray_literals()

    def stray_literals(self):
        """A JNI-looking literal that no recognised lookup used is a missed indirection."""
        for source in self.sources:
            for token in source.tokens:
                if token.kind != "str" or token.value in self.consumed:
                    continue
                text = token.value
                if METHOD_DESCRIPTOR_RE.fullmatch(text):
                    self.add_unresolved(token.site(), f"literal {text!r} is a JNI method descriptor that no "
                                        "recognised lookup uses", None)
                elif CLASS_NAME_RE.fullmatch(text) and text.lstrip("[").removeprefix("L").startswith(JAVA_ROOTS):
                    self.add_unresolved(token.site(), f"literal {text!r} is a Java class name that no recognised "
                                        "lookup uses", [type_name(text)])


# --------------------------------------------------------------------------
# Source loading and profile assembly
# --------------------------------------------------------------------------

def checkout_commit(root):
    """HEAD of a checkout, read from its files so that nothing in it is executed."""
    git = Path(root) / ".git"
    if git.is_file():
        match = re.match(r"gitdir: (.+)", git.read_text().strip())
        git = (Path(root) / match.group(1)).resolve() if match else git
    head = git / "HEAD"
    if not head.is_file():
        return None
    value = head.read_text().strip()
    if not value.startswith("ref: "):
        return value
    ref = value[5:]
    if (git / ref).is_file():
        return (git / ref).read_text().strip()
    packed = git / "packed-refs"
    if packed.is_file():
        for line in packed.read_text().splitlines():
            if line.endswith(" " + ref):
                return line.split(" ")[0]
    return None


def load_sources(root, trees=SOURCE_TREES, excluded=EXCLUDED_TREES):
    root = Path(root)
    macros, sources, raw, seen = {}, [], [], set()
    selected = [(root / relative, name) for relative, name in trees]
    if not any(directory.is_dir() for directory, _ in selected):
        raise InventoryError(f"{root}: none of the Skiko JVM native source trees exist")
    for directory, platform_name in selected:
        if not directory.is_dir():
            continue
        for path in sorted(directory.rglob("*")):
            relative = path.relative_to(root).as_posix()
            if path.suffix.lower() in NATIVE_SUFFIXES and path.is_file() and relative not in seen:
                seen.add(relative)
                source = SourceFile(relative, platform_name)
                live, source.dead = preprocess(path.read_text(encoding="utf-8", errors="replace"), relative, macros)
                raw.append(live)
                sources.append(source)
    # A native tree this script has never classified must stop the run: skipping
    # it silently would turn "not scanned" into "no lookups".
    known = [directory for directory, _ in selected] + [root / relative for relative in excluded]
    unknown = [path.relative_to(root).as_posix() for path in sorted((root / "skiko" / "src").rglob("*"))
               if path.suffix.lower() in NATIVE_SUFFIXES and path.is_file()
               and not any(directory in path.parents for directory in known)]
    if unknown:
        raise InventoryError("native sources outside the classified trees (add the tree to SOURCE_TREES or "
                             "EXCLUDED_TREES): " + ", ".join(unknown[:10]))
    usable, conflicting = usable_macros(macros)
    for source, live in zip(sources, raw):
        source.tokens = merge_strings(expand_macros(live, usable))
    return sources, conflicting


def dead_lookups(sources):
    """Lookups inside `#if 0`: reported, never part of the profile."""
    return [(token.site(), token.value) for source in sources for index, token in enumerate(source.dead)
            if token.kind == "id" and token.value in JNI_LOOKUPS and index
            and source.dead[index - 1].value in ("->", ".")]


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def artifact_entry(path):
    name = Path(path).name
    entry = {"name": name, "sha256": sha256(path)}
    match = re.match(r"skiko-awt-runtime-([a-z]+)-([a-z0-9]+)-", name)
    if match:
        entry["os"], entry["arch"] = match.group(1), match.group(2)
    return entry


def _site_key(site):
    path, _, line = site.rpartition(":")
    return (path, int(line) if line.isdigit() else 0)


def build_profile(analyzer, skiko, ref, commit, artifacts):
    def members(table):
        return [{"name": name, "descriptor": descriptor, "static": static, "evidence": sorted(sites, key=_site_key)}
                for (name, descriptor, static), sites in sorted(table.items())]

    types = []
    for name in sorted(analyzer.types):
        entry = analyzer.types[name]
        # A class reached only through its members has no FindClass site of its own.
        evidence = entry["evidence"] or {site for table in (entry["methods"], entry["fields"])
                                         for sites in table.values() for site in sites}
        types.append({"type": name,
                      "platforms": ["all"] if "all" in entry["platforms"] else sorted(entry["platforms"]),
                      "evidence": sorted(evidence, key=_site_key),
                      "methods": members(entry["methods"]), "fields": members(entry["fields"])})
    return {
        "schema": SCHEMA,
        "profile": "skiko-jni",
        "skiko": skiko,
        "source": {"repository": REPOSITORY, "ref": ref, "commit": commit},
        "artifacts": sorted(artifacts, key=lambda a: ("os" in a, a["name"])),
        "replaces": list(REPLACES),
        "types": types,
        "unresolved": [{"site": site, "reason": reason, "conservative": keep} for site, reason, keep in
                       sorted(analyzer.unresolved, key=lambda u: (_site_key(u[0]), u[1], u[2]))],
    }


def render(profile):
    return json.dumps(profile, indent=2) + "\n"


def counts(profile):
    types = profile["types"]
    replaced = tuple(prefix + "." for prefix in profile["replaces"])
    return {"types": len(types),
            "arrayTypes": sum(t["type"].endswith("[]") for t in types),
            "replacedPackageTypes": sum(t["type"].startswith(replaced) and not t["type"].endswith("[]") for t in types),
            "methods": sum(len(t["methods"]) for t in types),
            "fields": sum(len(t["fields"]) for t in types),
            "unresolved": len(profile["unresolved"])}


def scan(source_root, natives=None):
    sources, conflicting = load_sources(source_root)
    analyzer = Analyzer(sources, conflicting, natives)
    analyzer.run()
    if analyzer.unclassified:
        raise InventoryError("calls on a JNIEnv that this script does not know as JNI functions: "
                             + ", ".join(f"{name} at {site}" for site, name in analyzer.unclassified[:10]))
    return analyzer


def jar_natives(javap, jar):
    """symbol -> (class, method, descriptor, is_static, class_is_final) for every native method of the jar."""
    natives = {}
    for cls in javap_classes(javap, [jar], jar_classes(jar)).values():
        for name, descriptor, static, native in cls["methods"]:
            if native:
                for symbol in native_symbols(cls["name"], name, descriptor):
                    natives[symbol] = (cls["name"], name, descriptor, static, cls["final"])
    return natives


def declaring_class(describe, start, kind, name, descriptor):
    """The class that declares a member looked up through `start`, following
    JVMS 5.4.3.2 (fields) and 5.4.3.3 (methods) as the JNI lookup itself does."""
    def declares(cls):
        return any(member[0] == name and member[1] == descriptor for member in cls[kind + "s"])

    def interfaces(cls, seen):
        for parent in cls["interfaces"]:
            described = describe(parent)
            if described is None or parent in seen:
                continue
            seen.add(parent)
            if declares(described):
                return parent
            found = interfaces(described, seen)
            if found:
                return found
        return None

    cls = describe(start)
    chain = []
    while cls is not None:
        if declares(cls):
            return cls["name"]
        if name == "<init>":
            return None  # constructors are never inherited
        chain.append(cls)
        if kind == "field":
            found = interfaces(cls, set())
            if found:
                return found
        cls = describe(cls["super"]) if cls["super"] else None
    if kind == "method":
        for cls in chain:
            found = interfaces(cls, set())
            if found:
                return found
    return None


def attribute_inherited(types, describe):
    """Move each member to its declaring class; a lookup through a subclass
    needs the member registered where it is declared."""
    moved = []
    for type_name_ in sorted(types):
        entry = types[type_name_]
        if type_name_.endswith("[]") or describe(type_name_) is None:
            continue
        for kind in ("method", "field"):
            table = entry[kind + "s"]
            for key in sorted(table):
                owner = declaring_class(describe, type_name_, kind, key[0], key[1])
                if owner is None or owner == type_name_:
                    continue  # undeclared members stay put and fail --check-jar
                target = types.setdefault(owner, {"platforms": set(), "evidence": set(), "methods": {}, "fields": {}})
                target["platforms"] |= entry["platforms"]
                target[kind + "s"].setdefault(key, set()).update(table.pop(key))
                moved.append((type_name_, owner, kind, key[0], key[1]))
    return moved


def generate(source_root, skiko, ref, commit, artifacts, jar=None, javap="javap", classpath=()):
    actual = checkout_commit(source_root)
    if actual and commit and actual != commit:
        raise InventoryError(f"the checkout is at {actual}, not at the requested commit {commit}")
    commit = commit or actual
    if not commit:
        raise InventoryError("--commit is required: the checkout has no readable .git/HEAD")
    analyzer = scan(source_root, jar_natives(javap, jar) if jar else None)
    analyzer.inherited = []
    if jar:
        cache = {}

        def describe(name):
            if name not in cache:
                cache[name] = javap_classes(javap, [jar] + list(classpath), [name]).get(name)
            return cache[name]

        cache.update(javap_classes(javap, [jar] + list(classpath),
                                   [n for n in analyzer.types if not n.endswith("[]")]))
        analyzer.inherited = attribute_inherited(analyzer.types, describe)
    return build_profile(analyzer, skiko, ref, commit, [artifact_entry(a) for a in artifacts]), analyzer


# --------------------------------------------------------------------------
# javap: the JDK's own class-file reader, so no class parser lives here
# --------------------------------------------------------------------------

def jar_classes(jar):
    with zipfile.ZipFile(jar) as archive:
        return sorted(name[:-6].replace("/", ".") for name in archive.namelist()
                      if name.endswith(".class") and not name.endswith("module-info.class"))


_CLASS_HEADER = re.compile(r"^(?P<mods>(?:[a-z-]+ )*)(?P<kind>class|interface|enum|@interface) (?P<name>[\w.$]+)")


def parse_javap(text):
    """`javap -s -p` output -> {class: {name, final, methods: [(name, descriptor, static, native)],
    fields: [(name, descriptor, static)]}}."""
    classes, current, pending = {}, None, None
    for line in text.splitlines():
        header = _CLASS_HEADER.match(line)
        if header and line.rstrip().endswith("{"):
            # Type arguments never matter for member resolution.
            plain = line
            while re.search(r"<[^<>]*>", plain):
                plain = re.sub(r"<[^<>]*>", "", plain)
            parents = re.search(r" extends ([\w.$, ]+?)(?: implements| \{)", plain)
            interfaces = re.search(r" implements ([\w.$, ]+?) \{", plain)
            names = [n.strip() for n in parents.group(1).split(",")] if parents else []
            is_interface = header.group("kind") != "class"
            current = {"name": header.group("name"), "final": "final " in header.group("mods"),
                       "super": None if is_interface else (names[0] if names else None),
                       "interfaces": names if is_interface else
                       [n.strip() for n in interfaces.group(1).split(",")] if interfaces else [],
                       "methods": [], "fields": []}
            classes[current["name"]] = current
            pending = None
        elif current is None:
            continue
        elif line.startswith("  ") and not line.startswith("   ") and line.rstrip().endswith(";"):
            pending = line.strip()[:-1]
        elif line.strip().startswith("descriptor:") and pending is not None:
            descriptor = line.split("descriptor:", 1)[1].strip()
            words = pending.split("(")[0].split()
            if descriptor.startswith("("):
                if pending.startswith("static {}"):
                    name = "<clinit>"
                else:
                    name = "<init>" if words[-1] == current["name"] else words[-1]
                current["methods"].append((name, descriptor, "static" in words[:-1], "native" in words[:-1]))
            else:
                current["fields"].append((words[-1], descriptor, "static" in words[:-1]))
            pending = None
    return classes


def javap_classes(javap, classpath, names, runner=None):
    """Describe the named classes with javap; a class it cannot find is simply absent."""
    if runner is None:
        executable = shutil.which(javap)
        if executable is None:
            raise InventoryError(f"{javap} not found on PATH; this check needs a JDK")

        def runner(arguments):
            return subprocess.run([executable] + arguments, capture_output=True, text=True).stdout
    classes, names = {}, sorted(set(names))
    options = ["-s", "-p"]
    if classpath:
        options += ["-cp", (";" if platform.system() == "Windows" else ":").join(str(p) for p in classpath)]
    # Batches keep the command line below the Windows limit.
    for start in range(0, len(names), 100):
        classes.update(parse_javap(runner(options + names[start:start + 100])))
    return classes


def element_class(name):
    while name.endswith("[]"):
        name = name[:-2]
    return None if name in PRIMITIVES.values() else name


def host_platform():
    return {"Darwin": "macos", "Linux": "linux", "Windows": "windows"}.get(platform.system(), "unknown")


def check_members(profile, classes, host):
    """Every profile entry against what javap reports. Returns (errors, not_checkable)."""
    errors, skipped = [], []
    for entry in profile["types"]:
        name = element_class(entry["type"])
        if name is None:
            continue
        cls = classes.get(name)
        if cls is None:
            platforms = entry["platforms"]
            if name.startswith(JDK_PACKAGES) and "all" not in platforms and host not in platforms:
                skipped.append(f"{entry['type']}: JDK class of {'/'.join(platforms)}, absent from the {host} JDK "
                               "running this check")
            else:
                errors.append(f"{entry['type']}: class not found")
            continue
        for kind, table in (("method", cls["methods"]), ("field", cls["fields"])):
            declared = {(member[0], member[1]): member[2] for member in table}
            for member in entry[kind + "s"]:
                key = (member["name"], member["descriptor"])
                label = f"{entry['type']}.{member['name']}" + ("" if kind == "method" else ":") + member["descriptor"]
                if key not in declared:
                    others = sorted(d for (n, d) in declared if n == member["name"])
                    errors.append(f"{label}: {kind} not declared in the class; " +
                                  (f"the class declares {member['name']} with {', '.join(others)}" if others
                                   else "the class declares nothing of that name (inherited members are not accepted)"))
                elif declared[key] != member["static"]:
                    errors.append(f"{label}: the profile says static={member['static']}, the class file says "
                                  f"static={declared[key]}")
    return errors, skipped


def check_jar(profile, jar, classpath, javap="javap", allow_unlisted=False, runner=None):
    """Returns (errors, not_checkable, notes, natives)."""
    errors, notes = [], []
    name, digest = Path(jar).name, sha256(jar)
    listed = {a["name"]: a["sha256"] for a in profile["artifacts"]}
    if name in listed and listed[name] != digest:
        errors.append(f"{name}: sha256 {digest} is not the {listed[name]} recorded in the profile")
    elif name not in listed and not allow_unlisted:
        errors.append(f"{name} (sha256 {digest}) is not an artifact of the skiko {profile['skiko']} profile")
    own = set(jar_classes(jar))
    wanted = {element_class(entry["type"]) for entry in profile["types"]} - {None}
    classes = javap_classes(javap, [jar] + list(classpath), own | wanted, runner)
    member_errors, skipped = check_members(profile, classes, host_platform())
    natives = sorted((c["name"], m[0], m[1], m[2], c["final"]) for c in classes.values() if c["name"] in own
                     for m in c["methods"] if m[3])
    notes.append(f"{name}: sha256 {digest}")
    notes.append(f"{len(own)} classes; {len(natives)} native method declarations in "
                 f"{len({n[0] for n in natives})} classes (the Java->native category, not part of the profile)")
    notes.append(f"{len(profile['types'])} profile types, {sum(len(t['methods']) for t in profile['types'])} methods "
                 f"and {sum(len(t['fields']) for t in profile['types'])} fields compared with javap -s -p")
    return errors + member_errors, skipped, notes, natives


# --------------------------------------------------------------------------
# Native library cross-check (plain byte scan, no object-file parser)
# --------------------------------------------------------------------------

def library_images(path):
    """(name, bytes) of each native library: the file itself or the libraries inside a runtime jar."""
    path = Path(path)
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as archive:
            members = [n for n in archive.namelist() if n.lower().endswith((".dylib", ".so", ".dll"))]
            if not members:
                raise InventoryError(f"{path}: no native library inside")
            return [(f"{path.name}!{member}", archive.read(member)) for member in members]
    return [(path.name, path.read_bytes())]


def library_platform(name):
    lowered = name.lower()
    return "macos" if lowered.endswith(".dylib") else "windows" if lowered.endswith(".dll") \
        else "linux" if lowered.endswith(".so") else None


_ROOTS_BYTES = "|".join(re.escape(root[:-1]) for root in JAVA_ROOTS).encode()
_FD = FIELD_DESCRIPTOR.encode()


def library_strings(data):
    """JNI-shaped strings of a library image.

    C string literals are NUL-terminated, and a linker may store one as the
    tail of a longer one, so the scans anchor on the terminator; a class name
    under a Java package root is taken even when other text precedes it.

    A method descriptor counts as a string only when a NUL or printable text
    precedes it. Behind any other byte it sits inside non-string data (machine
    code can spell "(B)I"); those are returned apart as (text, offset, byte)
    so the caller reports them instead of dropping them."""
    whole = {m.group(1).decode() for m in re.finditer(rb"(?<![\x21-\x7e])([\x21-\x7e]{3,})\x00", data)}
    rooted = {m.group(1).decode() for m in
              re.finditer(rb"(?<![/.])((?:" + _ROOTS_BYTES + rb")(?:/[\w$]+)+)\x00", data)}
    class_like = rooted | {s for s in whole if CLASS_NAME_RE.fullmatch(s)
                           and not any(s != tail and s.endswith(tail) for tail in rooted)}
    descriptors, embedded = set(), []
    for match in re.finditer(rb"(\((?:" + _FD + rb")*\)(?:" + _FD + rb"|V))\x00", data):
        before = data[match.start() - 1] if match.start() else 0
        if before == 0 or 0x21 <= before <= 0x7e:
            descriptors.add(match.group(1).decode())
        else:
            embedded.append((match.group(1).decode(), match.start(), before))
    objects = {m.group(1).decode() for m in re.finditer(rb"(?<![\w$/;()\[])(\[*L[\w$]+(?:/[\w$]+)+;)\x00", data)}
    symbols = {m.group(1).decode() for m in
               re.finditer(rb"(?<![A-Za-z0-9])_?(Java_[A-Za-z0-9_]+)(?![A-Za-z0-9_])", data)}
    return class_like, descriptors, embedded, objects, symbols


def check_library(profile, name, data, loadable=None, natives=None):
    """Compare one native library with the profile, in both directions.

    loadable: optional function mapping dotted names to the subset that javap
    can load; it explains class-shaped strings outside the Java package roots.
    """
    lib_platform = library_platform(name.split("!")[-1])
    class_like, descriptors, embedded, objects, symbols = library_strings(data)
    applicable = [t for t in profile["types"] if "all" in t["platforms"] or lib_platform in t["platforms"]]
    applicable_names = {t["type"] for t in applicable}
    platforms_of = {t["type"]: t["platforms"] for t in profile["types"]}
    method_descriptors = {m["descriptor"] for t in applicable for m in t["methods"]}
    field_descriptors = {f["descriptor"] for t in applicable for f in t["fields"]}
    unresolved = {u["conservative"].rsplit(" ", 1)[-1] for u in profile["unresolved"]}
    errors, notes, irrelevant, covered, undecided, unused = [], [], [], 0, [], []

    # library -> profile: nothing JNI-shaped in the binary may be unknown to the profile
    for text in sorted(class_like):
        dotted = type_name(text)
        if text in objects:
            continue  # an object descriptor, judged with the other descriptors below
        if dotted in applicable_names:
            covered += 1
        elif dotted in platforms_of:
            errors.append(f"{text}: profile lists it for {'/'.join(platforms_of[dotted])} only, but this "
                          f"{lib_platform} library names it")
        elif dotted in unresolved:
            notes.append(f"{text}: kept by an unresolved entry")
        elif text.startswith(JAVA_ROOTS):
            errors.append(f"{text}: Java class name in the library, missing from the profile")
        else:
            undecided.append(dotted)
    known = loadable(undecided) if loadable and undecided else set()
    for dotted in undecided:
        if dotted in known:
            errors.append(f"{dotted}: the library names a loadable class that is missing from the profile")
        else:
            irrelevant.append(dotted.replace(".", "/"))
    for text in sorted(descriptors - method_descriptors):
        errors.append(f"{text}: method descriptor in the library, not the descriptor of any profile method for "
                      f"{lib_platform}")
    for text, offset, before in embedded:
        if text not in method_descriptors:
            notes.append(f"{text} at offset {offset} follows byte 0x{before:02x}: not a string (a string starts "
                         "after a NUL or continues printable text), so it is not a JNI descriptor")
    for text in sorted(objects - field_descriptors):
        if type_name(text if text.startswith("[") else text[1:-1]) not in applicable_names:
            errors.append(f"{text}: object descriptor in the library, not covered by the profile")

    # profile -> library. A name the library never spells cannot be looked up by it, so an absent entry
    # is the profile keeping more than this library needs: reported, never a reason to drop the entry.
    for entry in profile["types"]:
        if entry["type"].endswith("[]"):
            continue  # array classes are created from their element class, never named
        jni_name = entry["type"].replace(".", "/")
        present = (jni_name + "\0").encode() in data
        if entry in applicable and not present:
            # a class taken from the receiver of a native method is spelled only inside Java_ symbols
            prefix = "Java_" + mangle(jni_name) + "_"
            if any(symbol.startswith(prefix) for symbol in symbols):
                notes.append(f"{entry['type']}: named only through its Java_ symbols (class taken from the "
                             "receiver of a native method)")
            else:
                unused.append(entry["type"])
                continue
        elif entry not in applicable and present:
            errors.append(f"{entry['type']}: listed for {'/'.join(entry['platforms'])} only, but its name is in "
                          f"this {lib_platform} library")
        if entry not in applicable:
            continue
        for kind in ("methods", "fields"):
            for member in entry[kind]:
                missing = [text for text in (member["name"], member["descriptor"])
                           if (text + "\0").encode() not in data]
                if not missing:
                    continue
                if (member["name"], member["descriptor"]) == THROW_NEW_CTOR and missing == [member["descriptor"]]:
                    notes.append(f"{entry['type']}.<init>(Ljava/lang/String;)V is not spelled in the library: the "
                                 "JNI runtime, not the library, looks this constructor up for ThrowNew")
                else:
                    unused.append(f"{entry['type']}.{member['name']}{member['descriptor']} "
                                  f"({', '.join(map(repr, missing))} not spelled)")

    summary = {"name": name, "sha256": hashlib.sha256(data).hexdigest(), "platform": lib_platform,
               "classLike": len(class_like), "covered": covered, "irrelevant": irrelevant, "unused": unused,
               "symbols": sorted(symbols)}
    if natives is not None:
        summary["resolved"], summary["missing"] = [], []
        declared = set()
        for native in natives:
            short, long_name = native_symbols(native[0], native[1], native[2])
            declared |= {short, long_name}
            summary["resolved" if short in symbols or long_name in symbols else "missing"].append(native)
        summary["undeclared"] = sorted(symbols - declared)
    return errors, notes, summary


# --------------------------------------------------------------------------
# Tracing-agent comparison
# --------------------------------------------------------------------------

_JAVA_TO_DESCRIPTOR = {v: k for k, v in PRIMITIVES.items()}


def descriptor_of(java_type):
    depth = 0
    while java_type.endswith("[]"):
        java_type, depth = java_type[:-2], depth + 1
    return "[" * depth + (_JAVA_TO_DESCRIPTOR.get(java_type) or "L" + java_type.replace(".", "/") + ";")


def compare_trace(profile, trace):
    """Coverage of the JNI-tagged records of a reachability-metadata.json.

    covered: traced types and members the profile lists;
    missing: traced records of the replaced packages that the profile lacks;
    foreignMembers: traced members of other profile types (JDK, Kotlin) that the
        profile does not list, i.e. lookups made by other native libraries;
    foreignTypes: traced records of types the profile does not contain at all;
    profileOnly: profile entries the trace never exercised.
    """
    index = {t["type"]: t for t in profile["types"]}
    replaced = tuple(prefix + "." for prefix in profile["replaces"])
    result = {"covered": [], "missing": [], "foreignMembers": [], "foreignTypes": [], "profileOnly": []}
    seen = set()
    for record in trace.get("reflection", []) + trace.get("jni", []):
        name = record.get("type")
        if not isinstance(name, str) or not (record.get("jniAccessible") or record in trace.get("jni", [])):
            continue
        entry = index.get(name)

        def miss(label):
            result["missing" if name.startswith(replaced) else
                   "foreignTypes" if entry is None else "foreignMembers"].append(label)

        if entry is None:
            miss(name)
        else:
            result["covered"].append(name)
            seen.add((name, None, None))
        for method in record.get("methods", []):
            arguments = "(" + "".join(descriptor_of(p) for p in method.get("parameterTypes", [])) + ")"
            matches = [m for m in (entry["methods"] if entry else [])
                       if m["name"] == method["name"] and m["descriptor"].startswith(arguments)]
            label = f"{name}.{method['name']}{arguments}"
            result["covered"].append(label) if matches else miss(label)
            seen.update((name, m["name"], m["descriptor"]) for m in matches)
        for field in record.get("fields", []):
            matches = [f for f in (entry["fields"] if entry else []) if f["name"] == field["name"]]
            label = f"{name}.{field['name']}"
            result["covered"].append(label) if matches else miss(label)
            seen.update((name, f["name"], f["descriptor"]) for f in matches)
    for entry in profile["types"]:
        if (entry["type"], None, None) not in seen:
            result["profileOnly"].append(entry["type"])
        for kind in ("methods", "fields"):
            for member in entry[kind]:
                if (entry["type"], member["name"], member["descriptor"]) not in seen:
                    result["profileOnly"].append(f"{entry['type']}.{member['name']}"
                                                 + (member["descriptor"] if kind == "methods" else ""))
    return result


# --------------------------------------------------------------------------
# Command line
# --------------------------------------------------------------------------

def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--source", help="Skiko checkout to scan; it is read as data, nothing in it is executed")
    parser.add_argument("--skiko", help="Skiko version of the checkout, e.g. 0.150.2")
    parser.add_argument("--ref", help="tag of the checkout, e.g. v0.150.2")
    parser.add_argument("--commit", help="commit of the checkout; compared with .git/HEAD when that exists")
    parser.add_argument("--artifact", action="append", default=[], help="published jar to hash into the profile")
    parser.add_argument("--jar", help="skiko-awt jar that proves receiver classes while generating "
                                      "(default: the skiko-awt-<version>.jar among --artifact)")
    parser.add_argument("--output", help="write the generated profile here (default: standard output)")
    parser.add_argument("--profile", help="profile to check; with --source it must equal the generated one")
    parser.add_argument("--check-jar", help="skiko-awt jar: every profile member must exist with its descriptor")
    parser.add_argument("--classpath", action="append", default=[],
                        help="jar holding profile classes that are neither Skiko's nor the JDK's (kotlin-stdlib)")
    parser.add_argument("--allow-unlisted-jar", action="store_true",
                        help="let --check-jar examine a jar that is not an artifact of the profile")
    parser.add_argument("--check-lib", action="append", default=[],
                        help="native library, or runtime jar containing one, to compare with the profile")
    parser.add_argument("--check-trace", help="reachability-metadata.json whose JNI-tagged records must be covered")
    parser.add_argument("--javap", default="javap")
    parser.add_argument("--report", action="store_true", help="print what was scanned and the profile counts")
    args = parser.parse_args(argv)
    failed = False
    try:
        analyzer = None
        if args.source:
            if not (args.skiko and args.ref):
                parser.error("--skiko and --ref are required with --source")
            jar = args.jar or next((a for a in args.artifact
                                    if re.fullmatch(r"skiko-awt-[\d.]+\.jar", Path(a).name)), None)
            profile, analyzer = generate(args.source, args.skiko, args.ref, args.commit, args.artifact, jar,
                                         args.javap, args.classpath)
            text = render(profile)
            if args.profile and Path(args.profile).read_text() != text:
                print(f"FAIL {args.profile} is not what {args.source} generates", file=sys.stderr)
                failed = True
            if args.output:
                Path(args.output).parent.mkdir(parents=True, exist_ok=True)
                Path(args.output).write_text(text)
            elif not (args.profile or args.report or args.check_jar or args.check_lib or args.check_trace):
                sys.stdout.write(text)
        elif args.profile:
            profile = json.loads(Path(args.profile).read_text())
        else:
            parser.error("--source or --profile is required")
        if profile.get("schema") != SCHEMA or profile.get("profile") != "skiko-jni":
            raise InventoryError(f"not a skiko-jni profile of schema {SCHEMA}")
        if args.report:
            report = {"skiko": profile["skiko"], "counts": counts(profile)}
            if analyzer is not None:
                sources = analyzer.sources
                report.update({
                    "files": {p: sum(s.platform == p for s in sources) for p in ("all",) + PLATFORMS},
                    "javaFunctionDefinitions": len(analyzer.native_definitions),
                    "registerNatives": analyzer.register_natives,
                    "deadCodeLookups": [f"{site} {name}" for site, name in dead_lookups(sources)],
                    "lookupsInsideConditionals": analyzer.conditional,
                    "inheritedMembers": [f"{kind} {name} {descriptor}: looked up through {via}, declared in {owner}"
                                         for via, owner, kind, name, descriptor in analyzer.inherited],
                })
            print(json.dumps(report, indent=2))
        natives, loadable = None, None
        if args.check_jar:
            errors, skipped, notes, natives = check_jar(profile, args.check_jar, args.classpath, args.javap,
                                                        args.allow_unlisted_jar)
            for note in notes:
                print("jar:", note)
            for item in skipped:
                print("jar: NOT VERIFIED", item)
            if analyzer is not None:
                defined = {name for name, _, _ in analyzer.native_definitions}
                declared = {symbol for n in natives for symbol in native_symbols(n[0], n[1], n[2])}
                orphans = sorted(f"{n[0]}.{n[1]}{n[2]}" for n in natives
                                 if not defined & set(native_symbols(n[0], n[1], n[2])))
                print(f"jar: {len(natives) - len(orphans)} of {len(natives)} native declarations have a Java_ "
                      f"function in the scanned sources ({len(defined)} functions defined)")
                for name in sorted(defined - declared):
                    print("jar: source function without a native declaration in this jar:", name)
                for name in orphans:
                    print("jar: native declaration without a Java_ function in the scanned sources:", name)
            for error in errors:
                print("jar: FAIL", error, file=sys.stderr)
            failed |= bool(errors)

            def loadable(names):
                return set(javap_classes(args.javap, [args.check_jar] + args.classpath, names))
        union, inputs = set(), 0
        for library in args.check_lib:
            for name, data in library_images(library):
                inputs += 1
                errors, notes, summary = check_library(profile, name, data, loadable, natives)
                print(f"lib: {name}: sha256 {summary['sha256']} ({summary['platform']})")
                print(f"lib: {name}: {summary['classLike']} class-shaped strings: {summary['covered']} profile types, "
                      f"{len(summary['irrelevant'])} irrelevant "
                      + ("(javap finds no such class in the jar, the class path or the JDK)" if loadable else
                         "(outside the Java package roots; add --check-jar to test them against the class path)"))
                for text in summary["irrelevant"]:
                    print(f"lib: {name}: irrelevant {text}")
                print(f"lib: {name}: {len(summary['symbols'])} Java_ symbols")
                if natives is not None:
                    union.update(summary["resolved"])
                    print(f"lib: {name}: {len(summary['resolved'])} of {len(natives)} native declarations have a "
                          f"Java_ symbol, {len(summary['missing'])} have none; "
                          f"{len(summary['undeclared'])} symbols have no declaration in the jar")
                    for native in summary["missing"]:
                        print(f"lib: {name}: no symbol for {native[0]}.{native[1]}{native[2]}")
                    for symbol in summary["undeclared"]:
                        print(f"lib: {name}: symbol without declaration {symbol}")
                for item in summary["unused"]:
                    print(f"lib: {name}: profile entry this library cannot look up (kept): {item}")
                for note in notes:
                    print(f"lib: {name}: note: {note}")
                for error in errors:
                    print(f"lib: {name}: FAIL {error}", file=sys.stderr)
                failed |= bool(errors)
        if natives is not None and inputs > 1:
            never = [n for n in natives if n not in union]
            print(f"lib: {len(natives) - len(never)} of {len(natives)} native declarations have a Java_ symbol in at "
                  f"least one of the {inputs} libraries")
            for native in never:
                print(f"lib: no symbol in any library for {native[0]}.{native[1]}{native[2]}")
        if args.check_trace:
            result = compare_trace(profile, json.loads(Path(args.check_trace).read_text()))
            print(f"trace: {len(result['covered'])} JNI-tagged types and members covered, {len(result['missing'])} "
                  f"of the replaced packages missing, {len(result['foreignMembers'])} other members of profile "
                  f"types, {len(result['foreignTypes'])} records of types outside the profile, "
                  f"{len(result['profileOnly'])} profile entries not in the trace")
            for item in result["missing"]:
                print("trace: FAIL missing:", item, file=sys.stderr)
            for key, label in (("foreignMembers", "not looked up by Skiko"), ("profileOnly", "profile only")):
                for item in result[key]:
                    print(f"trace: {label}: {item}")
            failed |= bool(result["missing"])
    except InventoryError as error:
        print(f"skiko-jni-inventory: {error}", file=sys.stderr)
        return 2
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
