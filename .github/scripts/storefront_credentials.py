"""Authenticate selected storefronts without sending release files."""

import json
import os
from datetime import date, datetime, timezone
from http.client import HTTPException, HTTPSConnection

SERVICES = {
    "modrinth": ("Modrinth", "MODRINTH_TOKEN", "api.modrinth.com", "/v2/user", "Authorization"),
    "curseforge": ("CurseForge", "CF_API_TOKEN", "minecraft.curseforge.com", "/api/game/versions", "X-Api-Token"),
}


def check_expiry(key, today):
    variable = key + "_EXPIRES_ON"
    value = os.getenv(variable)
    if not value:
        print(f"::warning::Set {variable} to enable expiry reminders if this token expires.")
        return True
    try:
        expiry = date.fromisoformat(value)
    except ValueError:
        print(f"::error::Use YYYY-MM-DD for {variable}.")
        return False
    days = (expiry - today).days
    if days <= 0:
        print(f"::error::{key} reached its recorded expiry date. Rotate it and update {variable}.")
        return False
    if days <= 30:
        window = next(limit for limit in (7, 14, 30) if days <= limit)
        print(f"::warning::{key} expires within {window} days ({expiry} UTC). Rotate it and update {variable}.")
    return True


def authenticate(service):
    name, key, host, path, header = SERVICES[service]
    token = os.getenv(key)
    if not token:
        print(f"::error::Missing {key} in the build and publish environment.")
        return False
    # Fixed HTTPS hosts only. Never follow redirects or print response bodies or exception text.
    client = HTTPSConnection(host, timeout=20)
    try:
        client.request("GET", path, headers={header: token, "User-Agent": "qb20nh/cbbg publication checks"})
        response = client.getresponse()
        if response.status != 200:
            print(f"::error::{name} authentication check returned HTTP {response.status}.")
            return False
        data = json.loads(response.read())
        if service == "modrinth":
            valid = isinstance(data, dict) and isinstance(data.get("id"), str) and data["id"]
        else:
            valid = isinstance(data, list) and data and isinstance(data[0], dict) and data[0].get("id")
        if not valid:
            print(f"::error::Unexpected {name} authentication response.")
            return False
    except (OSError, HTTPException, ValueError):
        print(f"::error::Could not verify {name} credentials. Check connectivity and token configuration.")
        return False
    finally:
        client.close()
    print(f"{name} authenticated.")
    return True


def check(selection, today):
    if selection != "both" and selection not in SERVICES:
        print("::error::Unknown storefront selection.")
        return False
    passed = True
    for service, config in SERVICES.items():
        if selection in ("both", service):
            if not check_expiry(config[1], today) or not authenticate(service):
                passed = False
    return passed


if __name__ == "__main__":
    raise SystemExit(0 if check(os.environ["SERVICES"], datetime.now(timezone.utc).date()) else 1)
