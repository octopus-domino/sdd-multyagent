import tempfile
import unittest
from pathlib import Path
from bridge import git
import vault


class Vault(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name)
        self.folder=self.root/"vault"
        self.graph=dict(head="a"*64,version=2,project="p",stale={},nodes=[
            dict(key="note:A",id="A",body="Заметка",title="Решение",links=[dict(type="uses",target="r")],kind="NOTE",file="",share=True,sha="a",source="Markdown",version=2),
            dict(key="r",id="REQ",body='{"id":"REQ"}',title="ТЗ",links=[],kind="requirement",file="",share=False,sha="b",source="s",version=1)])
        vault.export(self.graph,self.folder)

    def test_model_preserves_version(self):
        node=dict(self.graph["nodes"][0],kind="REQUIREMENT",source="Model")
        item=vault.note(vault.render(node,self.graph),node["key"])
        self.assertEqual((item["kind"],item["expected"]),("REQUIREMENT","a"))

    def test_roundtrip(self):
        self.assertEqual(vault.collect(self.folder)["notes"],[])
        source=self.folder/vault.filename("note:A")
        text=source.read_text("utf-8")
        self.assertIn(vault.filename("r"),text)
        source.write_text(text.replace("Заметка","Новое решение"),encoding="utf-8")
        result=vault.collect(self.folder)
        self.assertEqual(result["notes"][0]["body"],"Новое решение")
        self.assertTrue(result["notes"][0]["share"])
        source.unlink()
        self.assertTrue(vault.collect(self.folder)["notes"][0]["delete"])
        with self.assertRaises(FileExistsError):
            vault.export(self.graph,self.folder)

    def test_cannot_change_accepted_record(self):
        source=self.folder/vault.filename("r")
        source.write_text(source.read_text("utf-8").replace("REQ","NEW"),encoding="utf-8")
        n=vault.collect(self.folder)["notes"][0]
        self.assertTrue(n["id"].startswith("review-"))
        self.assertEqual(n["links"][0]["target"],"r")
        self.assertFalse(n["share"])
        source.unlink()
        with self.assertRaises(ValueError):
            vault.collect(self.folder)

    def test_git_uses_explicit_base_and_includes_deleted_files(self):
        git(self.root,"init","-b","main","-q")
        def commit():
            git(self.root,"add","-A")
            git(self.root,"-c","user.name=Test","-c","user.email=test@example.com","commit","-qm","fixture")
            return vault.branch(self.root,"refs/heads/main")
        path=self.root/"old.java"
        path.write_text("test")
        old=commit()
        path.unlink()
        (self.root/"new.java").write_text("new")
        new=commit()
        p=vault.git_patch(self.graph,self.root,old,"refs/heads/main")
        self.assertEqual(p["paths"],["new.java","old.java"])
        self.assertEqual(p["ref"],old+".."+new)
        self.assertEqual(vault.branch(self.root,"refs/heads/main"),new)

    def test_reject_secret(self):
        with self.assertRaises(ValueError):
            vault.save(dict(notes=["github_pat_"+"a"*40],paths=[]),self.root/"bad")

    def test_plain_obsidian_note(self):
        (self.folder/"Решение.md").write_text("See [[" + vault.filename("r")[:-3] + "]]",encoding="utf-8")
        item=vault.collect(self.folder)["notes"][0]
        self.assertEqual(item["links"],[{"type":"depends","target":"r"}])
        self.assertFalse(item["share"])
