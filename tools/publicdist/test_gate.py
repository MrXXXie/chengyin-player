"""Run in private worktree OR sanitized source-only snapshot. No private fixtures are shipped."""
from pathlib import Path
import gzip, io, json, sys, tempfile, unittest, zipfile
from unittest.mock import patch
import gate

ROOT=Path(__file__).resolve().parents[2]
def packed(payload):
    b=io.BytesIO()
    with zipfile.ZipFile(b,"w") as z:
        for n,data in payload:z.writestr(n,data)
    return b.getvalue()
class PublicPolicy(unittest.TestCase):
    def setUp(self):
        work=ROOT/"app"/"build"/"public-gate-fixtures";work.mkdir(parents=True,exist_ok=True);self.tmp=tempfile.TemporaryDirectory(dir=work);self.addCleanup(self.tmp.cleanup)
    def archive(self,kind,delta=(),remove=(),transform=lambda n,b:b):
        prefix="base/assets/" if kind=="aab" else "assets/"
        entries=[("settings.gradle.kts" if kind=="source" else ("base/manifest/AndroidManifest.xml" if kind=="aab" else "AndroidManifest.xml"),b"fixture")]
        for n in [*gate.trusted(),gate.DATA]:
            rel=n[len(gate.ASSETS):] if n.startswith(gate.ASSETS) else "legal/"+n
            if n not in remove:
                entries.append((n if kind=="source" else prefix+rel,transform(n,(ROOT/n).read_bytes())))
        p=Path(self.tmp.name)/"test";p.write_bytes(packed(entries+list(delta)))
        return p
    def test_gradle_private_catalogues_are_debug_only(self):
        # Structural regression for AGP SourceSet.srcDir rejecting a Provider.
        # Actual Gradle configuration and packaging must still pass in both modes.
        code=(ROOT/"app/build.gradle.kts").read_text("utf8")
        self.assertIn('require(!privateEqQa || qaBuild)',code)
        start='if (privateEqQa) {\n    // SourceSet.srcDir'
        private,tail=code.split(start,1)[1].split('\n// Audit the *actual*',1)
        self.assertIn('val privateDebugAssetDir = layout.buildDirectory.dir("generated/eqReferences-privateDebug").get().asFile',private)
        self.assertIn('into(privateDebugAssetDir)',private)
        self.assertIn('android.sourceSets.getByName("debug").assets.srcDir(privateDebugAssetDir)',private)
        self.assertIn('dependsOn(privateDebugAssets)',private)
        self.assertEqual(code.count('assets.srcDir(privateDebugAssetDir)'),1)
        self.assertEqual(code.count('eqReferences-privateDebug'),1)
        self.assertNotIn('privateDebugAssets.map',code)
        shared=code.split('val curatedAssets =',1)[1].split(start,1)[0]
        for filename in gate.BLOCK:
            self.assertIn(filename,private)
            self.assertNotIn(filename,shared)
        self.assertIn('if (v.buildType != "debug" || !privateEqQa)',tail)
    def test_apk(self): self.assertEqual(gate.verify(self.archive("apk"),"apk")["notices"],len(gate.trusted()))
    def test_aab(self): self.assertEqual(gate.verify(self.archive("aab"),"aab")["kind"],"aab")
    def test_source(self): self.assertEqual(gate.verify(self.archive("source"),"source")["kind"],"source")
    def test_required_notice_with_wrong_text(self):
        with self.assertRaisesRegex(ValueError,"altered notice"):gate.verify(self.archive("apk",transform=lambda n,b:b+"!".encode() if n=="NOTICE" else b),"apk")
    def test_required_notice_missing(self):
        with self.assertRaisesRegex(ValueError,"missing notices"):gate.verify(self.archive("source",remove=["licenses/AutoEq-LICENSE.txt"]),"source")
    def test_unreviewed_renamed_asset(self):
        with self.assertRaisesRegex(ValueError,"unreviewed"):gate.verify(self.archive("apk",[("assets/collage.bin",b"new")]),"apk")
    def test_unreviewed_variant_source_asset(self):
        with self.assertRaisesRegex(ValueError,"unreviewed"):gate.verify(self.archive("source",[("app/src/release/assets/mystery",b"new")]),"source")
    def test_legal_path_alias(self):
        # A notice at an alias must not mask absence of its real public path.
        n="app/src/main/assets/eq/NOTICE.txt"
        with self.assertRaisesRegex(ValueError,"unreviewed"):
            gate.verify(self.archive("apk",[("assets/legal/"+n,(ROOT/n).read_bytes())],remove=[n]),"apk")
    def test_approved_data_must_match_exact_hash(self):
        with self.assertRaisesRegex(ValueError,"unreviewed file bytes"):
            gate.verify(self.archive("apk",transform=lambda n,b:b+b"!" if n==gate.DATA else b),"apk")
    def test_approved_data_cannot_disappear(self):
        with self.assertRaisesRegex(ValueError,"missing notices or required data"):
            gate.verify(self.archive("source",remove=[gate.DATA]),"source")
    def test_feature_asset(self):
        with self.assertRaisesRegex(ValueError,"feature"):gate.verify(self.archive("aab",[("extra/assets/x",b"new")]),"aab")
    def test_blocked_name(self):
        with self.assertRaisesRegex(ValueError,"quarantined"):gate.verify(self.archive("source",[("fixture/preset_library.tsv.gz.bin",b"dummy")]),"source")
    def test_renamed_recompressed_and_nested_outside_assets(self):
        clean=b"independently invented negative fixture; not from a dataset"
        with patch.object(gate,"DENY",{gate.sha(clean)}):
            for data in (clean,gzip.compress(clean),packed([("inside.bin",gzip.compress(clean))])):
                with self.subTest(size=len(data)),self.assertRaisesRegex(ValueError,"quarantined"):
                    gate.verify(self.archive("apk",[("lib/arm64-v8a/renamed.so",data)]),"apk")
    def test_traversal(self):
        with self.assertRaisesRegex(ValueError,"unsafe member"):gate.verify(self.archive("apk",[("data/../x",b"x")]),"apk")
    def test_collision(self):
        with self.assertRaisesRegex(ValueError,"duplicate"):gate.verify(self.archive("apk",[("assets/legal/noTICE",b"x")]),"apk")
    def test_secret(self):
        with self.assertRaisesRegex(ValueError,"non-public"):gate.verify(self.archive("source",[("keys/test.jks",b"fake")]),"source")
    def test_private_bytes_if_privately_available(self):
        paths=[ROOT/p for p in gate.OMIT]
        if not all(p.is_file() for p in paths):self.skipTest("no quarantined reference files (normal public source)")
        for p in paths:
            data=p.read_bytes()
            for sample in ([data,gzip.decompress(data),gzip.compress(gzip.decompress(data),mtime=1)] if data.startswith(b"\x1f\x8b") else [data]):
                with self.subTest(asset=p.name),self.assertRaisesRegex(ValueError,"quarantined"):
                    gate.verify(self.archive("apk",[("resources/renamed-x",sample)]),"apk")
if __name__=="__main__":unittest.main(verbosity=2)
