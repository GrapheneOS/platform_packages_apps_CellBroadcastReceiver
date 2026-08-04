import os
import re
import sys
import argparse

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
RES_DIR = os.path.join(BASE_DIR, 'res')
CONFIG_XML = os.path.join(RES_DIR, 'values', 'config.xml')

def extract_network_code(folder_name):
    match = re.search(r'mcc(\d+)(?:-mnc(\d+))?', folder_name)
    return match.group(0) if match else None

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true', help='Check if config is up-to-date')
    parser.add_argument('--dump-actual', metavar='FILE', help='Dump extracted aliases to text file')
    args = parser.parse_args()

    aliases = set()

    for item in sorted(os.listdir(RES_DIR)):
        item_path = os.path.join(RES_DIR, item)
        if os.path.islink(item_path) and 'values-mcc' in item:
            target = os.path.basename(os.readlink(item_path))
            src_code = extract_network_code(item)
            tgt_code = extract_network_code(target)

            if src_code and tgt_code and src_code != tgt_code:
                aliases.add(f"{src_code}:{tgt_code}")

    if args.dump_actual:
        with open(args.dump_actual, 'w') as f:
            for alias in sorted(aliases):
                f.write(f"{alias}\n")
        sys.exit(0)

    with open(CONFIG_XML, 'r') as f:
        content = f.read()

    new_block = '    <!-- Aliases for dynamic configuration derived from filesystem symlinks.\n'
    new_block += '         Do not edit manually. Run python3 generate_mcc_aliases.py to update. -->\n'
    new_block += '    <string-array name="dynamic_config_aliases">\n'
    for alias in sorted(aliases):
        new_block += f'        <item>{alias}</item>\n'
    new_block += '    </string-array>\n'

    if args.check:
        if new_block in content:
            print("Data generator presubmit passed! All aliases match.")
            sys.exit(0)
        else:
            print("\n[ERROR] res/values/config.xml is out of sync with the symlinks!")
            print("Please run 'python3 generate_mcc_aliases.py' locally to update it.\n")
            sys.exit(1)
    else:
        pattern = r'    <!-- Aliases for dynamic configuration.*?    <string-array name="dynamic_config_aliases">.*?</string-array>\n'
        if re.search(pattern, content, flags=re.DOTALL):
            content = re.sub(pattern, new_block, content, flags=re.DOTALL)
        else:
            old_pattern = r'    <string-array name="dynamic_config_aliases">.*?</string-array>\n'
            if re.search(old_pattern, content, flags=re.DOTALL):
                content = re.sub(old_pattern, "", content, flags=re.DOTALL)
            content = content.replace('</resources>', new_block + '</resources>')

        with open(CONFIG_XML, 'w') as f:
            f.write(content)

        print("Successfully updated res/values/config.xml (and injected warning comments)!")

if __name__ == '__main__':
    main()
