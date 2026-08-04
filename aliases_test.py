import unittest
import os
import sys
from pathlib import Path

class CheckConfigAliasesTest(unittest.TestCase):
    def test_config_matches_symlinks(self):
        # 1. Defeat the Cloud Sandbox by searching iteratively for the packaged test files
        config_xml, manifest = None, None

        search_roots = set([Path(__file__).resolve().parent, Path(os.getcwd()), Path(sys.argv[0]).resolve().parent])
        for root_dir in search_roots:
            if config_xml and manifest: break
            try:
                for root, dirs, files in os.walk(root_dir):
                    if 'config.xml' in files and config_xml is None:
                        config_xml = Path(root) / 'config.xml'
                    if 'actual_symlinks.tmp' in files and manifest is None:
                        manifest = Path(root) / 'actual_symlinks.tmp'
                    if root.count(os.sep) - str(root_dir).count(os.sep) > 4:
                        del dirs[:]
            except Exception:
                pass

        self.assertIsNotNone(config_xml, "Could not find 'config.xml'")
        self.assertIsNotNone(manifest, "Could not find 'actual_symlinks.tmp' snapshot")

        # 2. Extract
        with open(manifest, 'r') as f:
            aliases = sorted([line.strip() for line in f if line.strip()])

        # 3. Build expected block
        expected_block = '    <!-- Aliases for dynamic configuration derived from filesystem symlinks.\n'
        expected_block += '         Do not edit manually. Run python3 generate_mcc_aliases.py to update. -->\n'
        expected_block += '    <string-array name="dynamic_config_aliases">\n'
        for alias in aliases:
            expected_block += f'        <item>{alias}</item>\n'
        expected_block += '    </string-array>\n'

        # 4. Compare strictly against the checked-in config.xml
        with open(config_xml, 'r') as f:
            content = f.read()

        self.assertIn(expected_block, content,
            "\n[FATAL] res/values/config.xml does not match! Please run 'python3 generate_mcc_aliases.py' locally.")

if __name__ == '__main__':
    unittest.main(verbosity=2)
