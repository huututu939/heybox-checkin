#!/usr/bin/env python3
"""盒签 Agent 模式客户端（HEYBOX-AGENT/1）。

只用 Python 3 标准库。用法：

    python3 heybox_agent.py "heybox-agent://IP:PORT?t=TOKEN" <command> [args]

命令：ping / list-recipes / get-recipe ID / put-recipe FILE / delete-recipe ID /
test-recipe ID / set-credential ID [--cookie k=v]... [--secret k=v]... /
list-scripts / get-script ID / put-script FILE / delete-script ID / test-script ID /
probe URL [--method GET] [--header "K: V"]... [--data TEXT] / accounts

握手：App 先发 HEYBOX-AGENT/1 与 NONCE；客户端回 AUTH = HMAC-SHA256(token, nonce)
的 hex，token 不发明文。之后请求/响应是 Req/Res 长度前缀 JSON 帧。
"""

import argparse
import hashlib
import hmac
import json
import socket
import sys
import urllib.parse


class AgentError(Exception):
    """协议/远端错误。"""

    def __init__(self, code, message, details=None):
        self.code = code
        self.message = message
        self.details = details
        super().__init__("%s: %s" % (code, message))


def parse_pairing(pairing):
    """解析 heybox-agent://host:port?t=token。"""
    parsed = urllib.parse.urlparse(pairing.strip())
    if parsed.scheme != "heybox-agent":
        raise ValueError("配对串必须以 heybox-agent:// 开头")
    host = parsed.hostname
    port = parsed.port
    if not host or not port:
        raise ValueError("配对串缺少地址或端口")
    query = urllib.parse.parse_qs(parsed.query)
    token = (query.get("t") or [""])[0]
    if len(token) != 32 or any(c not in "0123456789abcdef" for c in token):
        raise ValueError("配对串里的 token 不合法")
    return host, int(port), token


class AgentClient:
    def __init__(self, pairing, timeout=15.0):
        self.host, self.port, self.token = parse_pairing(pairing)
        self.timeout = timeout
        self.sock = None
        self.file = None
        self._seq = 0

    def __enter__(self):
        self.connect()
        return self

    def __exit__(self, *exc):
        self.close()

    def connect(self):
        self.close()
        sock = socket.create_connection((self.host, self.port), timeout=self.timeout)
        sock.settimeout(self.timeout)
        f = sock.makefile("rb")
        proto = f.readline().decode("utf-8").strip()
        if proto != "HEYBOX-AGENT/1":
            sock.close()
            raise AgentError("BAD_REQUEST", "App 返回的协议不在预期内：%r" % proto)
        nonce_line = f.readline().decode("utf-8").strip()
        if not nonce_line.startswith("NONCE "):
            sock.close()
            raise AgentError("BAD_REQUEST", "握手格式不对")
        nonce = nonce_line.split(" ", 1)[1]
        auth = hmac.new(
            self.token.encode("ascii"),
            nonce.encode("ascii"),
            hashlib.sha256,
        ).hexdigest()
        sock.sendall(("AUTH %s\n" % auth).encode("ascii"))
        reply = f.readline().decode("utf-8").strip()
        if reply != "OK":
            sock.close()
            raise AgentError("UNAUTHENTICATED", "握手被拒绝（配对串过期或不对）")
        self.sock = sock
        self.file = f

    def close(self):
        if self.file is not None:
            try:
                self.file.close()
            except Exception:
                pass
            self.file = None
        if self.sock is not None:
            try:
                self.sock.close()
            except Exception:
                pass
            self.sock = None

    def _read_exact(self, n):
        data = self.file.read(n)
        if data is None or len(data) != n:
            raise AgentError("BAD_REQUEST", "连接中断")
        return data

    def request(self, method, params=None):
        if self.sock is None or self.file is None:
            self.connect()
        self._seq += 1
        req_id = "r%d" % self._seq
        payload = json.dumps(
            {"id": req_id, "method": method, "params": params or {}},
            ensure_ascii=False,
        ).encode("utf-8")
        if len(payload) > 512 * 1024:
            raise ValueError("请求超过 512 KiB 帧上限")
        self.sock.sendall(("REQ %d\n" % len(payload)).encode("ascii"))
        self.sock.sendall(payload)
        line = self.file.readline().decode("utf-8").strip()
        if not line.startswith("RES "):
            raise AgentError("BAD_REQUEST", "响应帧头不对：%r" % line)
        length = int(line.split(" ", 1)[1])
        if length < 0 or length > 512 * 1024 + 16 * 1024:
            raise AgentError("BAD_REQUEST", "响应帧过大")
        body = self._read_exact(length).decode("utf-8")
        resp = json.loads(body)
        if not resp.get("ok"):
            err = resp.get("error") or {}
            raise AgentError(err.get("code", "INTERNAL"), err.get("message", "请求失败"), err.get("details"))
        return resp.get("result")

    # 配方方法 -------------------------------------------------------------

    def ping(self):
        return self.request("PING")

    def list_recipes(self):
        return self.request("LIST_RECIPES")

    def get_recipe(self, recipe_id):
        return self.request("GET_RECIPE", {"id": recipe_id})

    def put_recipe(self, yaml_text):
        return self.request("PUT_RECIPE", {"yaml": yaml_text})

    def delete_recipe(self, recipe_id):
        return self.request("DELETE_RECIPE", {"id": recipe_id})

    def set_credential(self, recipe_id, cookies=None, secrets=None):
        params = {"id": recipe_id}
        if cookies is not None:
            params["cookies"] = cookies
        if secrets is not None:
            params["secrets"] = secrets
        return self.request("SET_CREDENTIAL", params)

    def test_recipe(self, recipe_id):
        return self.request("TEST_RECIPE", {"id": recipe_id})

    def probe(self, url, method="GET", headers=None, body=None):
        params = {"method": method, "url": url}
        if headers:
            params["headers"] = headers
        if body is not None:
            params["body"] = body
        return self.request("PROBE", params)

    def list_custom_accounts(self):
        return self.request("LIST_CUSTOM_ACCOUNTS")

    # 脚本方法 -------------------------------------------------------------

    def list_scripts(self):
        return self.request("LIST_SCRIPTS")

    def get_script(self, script_id):
        return self.request("GET_SCRIPT", {"id": script_id})

    def put_script(self, yaml_text):
        return self.request("PUT_SCRIPT", {"yaml": yaml_text})

    def delete_script(self, script_id):
        return self.request("DELETE_SCRIPT", {"id": script_id})

    def test_script(self, script_id):
        return self.request("TEST_SCRIPT", {"id": script_id})


def parse_kv(items):
    out = {}
    for item in items or []:
        if "=" not in item:
            raise ValueError("需要 key=value：%s" % item)
        k, v = item.split("=", 1)
        out[k] = v
    return out


def parse_header(items):
    out = {}
    for item in items or []:
        if ":" not in item:
            raise ValueError("请求头需要 'Name: Value' 格式：%s" % item)
        k, v = item.split(":", 1)
        out[k.strip()] = v.strip()
    return out


def main(argv=None):
    parser = argparse.ArgumentParser(description="盒签 Agent 模式客户端（HEYBOX-AGENT/1）")
    parser.add_argument("pairing", help="heybox-agent://IP:PORT?t=TOKEN")
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("ping")
    sub.add_parser("list-recipes")
    sub.add_parser("accounts")

    p_get = sub.add_parser("get-recipe")
    p_get.add_argument("id")

    p_put = sub.add_parser("put-recipe")
    p_put.add_argument("file")

    p_del = sub.add_parser("delete-recipe")
    p_del.add_argument("id")

    p_test = sub.add_parser("test-recipe")
    p_test.add_argument("id")

    p_cred = sub.add_parser("set-credential")
    p_cred.add_argument("id")
    p_cred.add_argument("--cookie", action="append", default=[], metavar="KEY=VALUE")
    p_cred.add_argument("--secret", action="append", default=[], metavar="KEY=VALUE")

    p_probe = sub.add_parser("probe")
    p_probe.add_argument("url")
    p_probe.add_argument("--method", default="GET")
    p_probe.add_argument("--header", action="append", default=[], metavar="NAME: VALUE")
    p_probe.add_argument("--data", default=None)

    sub.add_parser("list-scripts")

    p_get_script = sub.add_parser("get-script")
    p_get_script.add_argument("id")

    p_put_script = sub.add_parser("put-script")
    p_put_script.add_argument("file")

    p_del_script = sub.add_parser("delete-script")
    p_del_script.add_argument("id")

    p_test_script = sub.add_parser("test-script")
    p_test_script.add_argument("id")

    args = parser.parse_args(argv)
    try:
        with AgentClient(args.pairing) as client:
            if args.command == "ping":
                result = client.ping()
            elif args.command == "list-recipes":
                result = client.list_recipes()
            elif args.command == "accounts":
                result = client.list_custom_accounts()
            elif args.command == "get-recipe":
                result = client.get_recipe(args.id)
            elif args.command == "put-recipe":
                with open(args.file, "r", encoding="utf-8") as fh:
                    result = client.put_recipe(fh.read())
            elif args.command == "delete-recipe":
                result = client.delete_recipe(args.id)
            elif args.command == "test-recipe":
                result = client.test_recipe(args.id)
            elif args.command == "set-credential":
                cookies = parse_kv(args.cookie) if args.cookie else None
                secrets = parse_kv(args.secret) if args.secret else None
                result = client.set_credential(args.id, cookies=cookies, secrets=secrets)
            elif args.command == "probe":
                result = client.probe(
                    args.url,
                    method=args.method,
                    headers=parse_header(args.header) if args.header else None,
                    body=args.data,
                )
            elif args.command == "list-scripts":
                result = client.list_scripts()
            elif args.command == "get-script":
                result = client.get_script(args.id)
            elif args.command == "put-script":
                with open(args.file, "r", encoding="utf-8") as fh:
                    result = client.put_script(fh.read())
            elif args.command == "delete-script":
                result = client.delete_script(args.id)
            elif args.command == "test-script":
                result = client.test_script(args.id)
            else:
                raise ValueError("未知命令")
            print(json.dumps(result, ensure_ascii=False, indent=2))
    except AgentError as e:
        err = {"error": {"code": e.code, "message": e.message}}
        if e.details is not None:
            err["error"]["details"] = e.details
        print(json.dumps(err, ensure_ascii=False, indent=2), file=sys.stderr)
        return 2
    except Exception as e:
        print(json.dumps({"error": {"code": "CLIENT_ERROR", "message": str(e)}}, ensure_ascii=False), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
