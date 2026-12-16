"""Render a new isolated Keycloak realm without users or passwords."""
import argparse
import json
import re
from urllib.parse import urlsplit


def realm(origin, profiles):
    url = urlsplit(origin)
    if (url.scheme != "https" or not url.hostname or url.username is not None
            or origin != "https://" + url.netloc or not re.fullmatch(r"[A-Za-z0-9.-]+(:[0-9]+)?", url.netloc)):
        raise ValueError("use an exact HTTPS origin without trailing slash")
    if not profiles or any(not re.fullmatch(r"[A-Za-z0-9_.-]+", role) for role in profiles):
        raise ValueError("expected local profile IDs")
    urls = [origin + path for path in ["/", "/index.html", "/bpmn-pilot.html"]]
    return {
        "realm":"sdd", "enabled":True, "sslRequired":"all", "registrationAllowed":False,
        "accessTokenLifespan":300, "defaultSignatureAlgorithm":"RS256",
        "roles":{"client":{"sdd-api":[{"name":r} for r in sorted(set(profiles))]}},
        "clients":[
            {"clientId":"sdd-api","protocol":"openid-connect","bearerOnly":True,
             "standardFlowEnabled":False,"directAccessGrantsEnabled":False},
            {"clientId":"sdd-workspace","protocol":"openid-connect","publicClient":True,
             "standardFlowEnabled":True,"implicitFlowEnabled":False,"directAccessGrantsEnabled":False,
             "serviceAccountsEnabled":False,"redirectUris":urls,"webOrigins":[origin],
             "attributes":{"pkce.code.challenge.method":"S256","post.logout.redirect.uris":"##".join(urls)},
             "defaultClientScopes":["basic","roles","profile","email"],
             "protocolMappers":[{"name":"SDD API audience","protocol":"openid-connect",
               "protocolMapper":"oidc-audience-mapper","config":{"included.client.audience":"sdd-api",
               "access.token.claim":"true","id.token.claim":"false"}}]}
        ]
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("origin")
    parser.add_argument("profiles", nargs="+")
    args = parser.parse_args()
    print(json.dumps(realm(args.origin,args.profiles),indent=2))
