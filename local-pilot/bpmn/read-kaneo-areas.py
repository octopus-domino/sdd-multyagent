"""Read-only M0 probe; prints only visible workspace IDs and names, never API keys."""
import argparse
import getpass
import json
import os
import re
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--json',action='store_true')
    args=parser.parse_args()
    key=os.environ.get("KANEO_API_KEY") or getpass.getpass("Kaneo API key (workspace:read; hidden): ")
    if not re.fullmatch(r"[!-~]{16,1024}",key):raise RuntimeError("Invalid API key format")
    opener=build_opener(ProxyHandler({}),NoRedirect())
    req=Request("http://127.0.0.1:8095/api/workspace",headers={"Authorization":"Bearer "+key,"Accept":"application/json"})
    try:
        with opener.open(req,timeout=15) as response:
            raw=response.read(262145)
    except HTTPError as error:
        raise RuntimeError(f"Kaneo workspace directory HTTP {error.code}; inspect API version and scope") from None
    if len(raw)>262144:raise RuntimeError("Directory response exceeds limit")
    data=json.loads(raw)
    if not isinstance(data,list) or len(data)>200:raise RuntimeError("Unexpected workspace list contract")
    areas=[]
    for row in data:
        if not isinstance(row,dict) or not isinstance(row.get("id"),str) or not isinstance(row.get("name"),str):
            raise RuntimeError("Unexpected workspace object")
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,128}",row["id"]) or not row["name"].strip() or len(row["name"])>300:
            raise RuntimeError("Invalid workspace ID or display name")
        areas.append({"id":row["id"],"name":row["name"]})
    if len({a["id"] for a in areas})!=len(areas):raise RuntimeError("Duplicate workspace ID")
    print(json.dumps(areas,ensure_ascii=True,indent=2))
    if not args.json:print("PASS: Kaneo named areas directory; read only. No roles inferred.")
if __name__=="__main__":main()
