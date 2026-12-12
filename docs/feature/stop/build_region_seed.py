"""행정표준코드관리시스템 법정동코드 전체자료로 stop.region 시드 CSV를 만든다.

사용법: python3 -I build_region_seed.py <법정동코드 전체자료.txt> <출력 CSV>
- 입력은 code.go.kr '법정동코드 전체자료' zip 안의 텍스트(CP949, 탭 구분: 법정동코드, 법정동명, 폐지여부)다.
- 폐지여부가 '존재'인 행만 쓴다.
- 시도: 코드 뒤 8자리가 0인 행. 코드는 앞 2자리, parent_code는 Liquibase가 NULL로 읽는 문자열 NULL.
- 시군구: 코드 뒤 5자리가 0인 행(시도 행 제외). 코드는 앞 5자리, 이름은 시도 이름을 뺀 마지막 단어.
- 일반구(예: 수원시 장안구, 이름이 '시도 시 구' 세 단어)는 넣지 않는다.
- 세종특별자치시는 자료에 시도 행이 없고 시군구 행(36110)만 있어, 그 이름으로 시도 36을 만든다.
"""
import csv
import sys


def main(source: str, target: str) -> None:
    with open(source, encoding="cp949") as f:
        rows = [[c.strip() for c in line.rstrip("\r\n").split("\t")] for line in f.readlines()[1:]]
    existing = [r for r in rows if r[2] == "존재"]

    sido = {r[0][:2]: r[1] for r in existing if r[0][2:] == "00000000"}
    sigungu = []
    general_gu = 0
    for code, name, _ in (r for r in existing if r[0][5:] == "00000" and r[0][2:] != "00000000"):
        words = name.split()
        if len(words) == 3 and words[1].endswith("시") and words[2].endswith("구"):
            general_gu += 1
            continue
        if len(words) == 1 and code[:2] not in sido:
            sido[code[:2]] = words[0]
            sigungu.append((code[:5], words[0], code[:2]))
            continue
        if len(words) != 2 or words[0] != sido.get(code[:2]):
            raise SystemExit(f"예상하지 못한 시군구 행: {code} {name}")
        sigungu.append((code[:5], words[1], code[:2]))

    names = [(parent, name) for _, name, parent in sigungu]
    if len(set(names)) != len(names):
        raise SystemExit("같은 시도 안에 이름이 같은 시군구가 있다")

    with open(target, "w", encoding="utf-8", newline="") as f:
        out = csv.writer(f, lineterminator="\n")
        out.writerow(["code", "name", "level", "parent_code", "active"])
        for code in sorted(sido):
            out.writerow([code, sido[code], "SIDO", "NULL", "true"])
        for code, name, parent in sorted(sigungu):
            out.writerow([code, name, "SIGUNGU", parent, "true"])

    print(f"시도 {len(sido)}, 시군구 {len(sigungu)}, 제외한 일반구 {general_gu}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
