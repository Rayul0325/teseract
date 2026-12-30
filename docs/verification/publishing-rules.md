# 공개할 때 걸리는 규정

2026-12-24에 원래 페이지를 직접 받아 읽었다. 주인이 공개를 정할 때 쓰는 자료다. 아무것도 올리거나 보내지 않았고, 물어보지도 않았다. 규정은 바뀌므로 올리기 직전에 다시 읽는다. 법률 조언이 아니다.

## 먼저 볼 것

1. **모드린스는 AI가 대부분 만든 프로젝트를 공개로 받지 않는다.** 2026-08-13부터다. 실행 파일보다 이것이 더 큰 걸림돌이다. 테서랙트는 코드의 대부분을 AI가 썼다.
2. **실행 파일을 넣거나 ffmpeg를 받는 것을 금지하는 글은 두 곳 모두에서 찾지 못했다.** 허락한다는 글도 없다.
3. **모드린스에서는** 실행 파일의 소스와, 자동으로 만들었다는 증거를 요구받을 수 있다.
4. **커스포지에서는** 자동 검사가 "막아 둔 파일이나 확장자"를 거절한다. 그 목록은 공개되어 있지 않다. 올려 보거나 물어보기 전에는 모른다.
5. **마인크래프트 규정에서는** 모드 배포가 된다. 이름은 "Teseract"처럼 쓰고, "공식이 아니다"라는 글과 연락처를 눈에 띄게 넣어야 한다.

## 사실: 마인크래프트

[EULA](https://www.minecraft.net/en-us/eula)와 [이용 지침](https://www.minecraft.net/en-us/usage-guidelines)에서.

- **모드는 나눠 줘도 된다. 모드를 합친 게임은 안 된다.** "Basically, Mods are okay to distribute; hacked versions or Modded Versions of the game client or server software are not okay to distribute."
- 모드란 "something original that you or someone else created that doesn't contain a substantial part of our copyrightable code or content"다. 무엇이 모드인지는 모장이 마지막에 정한다.
- 직접 만든 모드는 만든 사람 것이다. 조건은 "as long as you don't sell them for money / try to make money from them"이다.
- 이용 지침은 모드에 조건 셋을 단다. 모드만 나눠 줄 것, 게임에서 번 것을 진짜 돈으로 바꾸게 하지 말 것, 게임 밖에서 산 것이 있는지 확인해 기능을 열고 닫지 말 것.
- **이름.** 마인크래프트라는 말은 둘째 이름이나 설명에, 무엇인지 알리는 데 필요할 때만 쓴다. "You may not use the Minecraft name as the primary or dominant name or title." 로고나 그 밖의 브랜드 요소는 우리 로고에 쓰지 못한다.
- **공식처럼 보이면 안 된다.** 책임이 모장이 아니라 우리에게 있다는 것, 누가 냈는지, 어디로 연락하는지를 밝힌다. 연락 방법으로 "chat and forum links are not acceptable methods"라고 못박았다.
- 제품, 목록, 설명, 웹사이트에 이런 글을 눈에 띄게 넣는다: "NOT AN OFFICIAL MINECRAFT [PRODUCT/SERVICE/EVENT/etc.]. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT"
- **나눠 주기만 해도 "상업적 이용"의 규칙을 따른다.** 지침은 다른 사람과 나누면 돈을 받지 않아도 그렇게 부른다.
- 모장은 어떤 프로젝트가 지침에 맞는지 상담해 주지 않는다고 한다.
- 실행 파일이나 프로그램 내려받기를 말하는 글은 없다.

## 사실: 모드린스

- **AI.** [콘텐츠 규칙](https://modrinth.com/legal/rules)(2026-08-13 고침) 6절: "Projects cannot be entirely or primarily comprised of content created or derived from generative AI output." 6.2절: "Projects may not be published publicly if the contents are primarily or entirely a product of AI output."
- [AI 설명 글](https://support.modrinth.com/en/articles/16551575-disclosure-and-usage-of-ai)(2026-08-24)은 막는 대상을 "little-to-no human input beyond prompting or testing"으로 풀어 쓴다. 한 부분에 AI를 많이 썼어도 다른 부분에 사람이 만든 것이 상당히 있으면 받을 수 있다고 한다. 막힌 프로젝트도 대개 링크로만 보이게(unlisted)는 올릴 수 있다고 한다.
- 받아 주더라도 AI로 만든 코드, 글, 번역은 표시해야 한다. **아이콘과 소개 그림에는 AI가 만든 그림을 쓸 수 없다.**
- **실행 파일.** 콘텐츠 규칙과 [이용 약관](https://modrinth.com/legal/terms)에 실행 파일, 서명, 소스 공개 의무를 말하는 글은 없다. 약관은 해로운 프로그램을 금지하고, 어떤 까닭으로든 거절할 수 있다고 한다.
- 심사하는 사람이 쓰는 [답장 틀](https://github.com/modrinth/code/blob/main/packages/moderation/src/data/messages/checklist/messages/tech-review/request-source-bin.md)이 공개되어 있다. "provide the source code or equivalent origin for any native code or binary files in use by this project"라고 요구한다.
  - 우리가 만든 것: 소스와 만든 파일이 맞는지 확인할 수 있어야 하고, "built through transparent automation"이어야 한다. 소스는 심사하는 사람에게만 보여 줘도 된다.
  - 남이 만든 것: 정확한 판과 함께, 믿을 만한 공개 출처의 링크를 준다.
- **표시 의무.** [표시 안내](https://support.modrinth.com/en/articles/16567675-content-disclosures)(2026-10-22)의 "External System Interactions"는 게임 밖의 컴퓨터와 주고받는 것, 특히 예상하기 어려운 것을 표시하게 한다. 보기에 "connecting to other programs"가 있다. 모드의 본래 기능에서 당연히 예상되는 일은 빠진다. "AI functionality"는 AI가 있어야 돌아가는 것에 붙인다.
- **심사 시간.** 목표는 이틀이다. [지금 안내](https://support.modrinth.com/en/articles/8793355-project-review-times)는 4주 넘게, 때로는 두 달 넘게 걸릴 수 있다고 한다. 악성 코드 검사에 걸리면 기술 담당이 코드를 직접 본다.
- **모드린스 앱의 격리 기능.** [기술 설명](https://support.modrinth.com/en/articles/18689719-sandboxing-technical-details)에 따르면 켜면 `%APPDATA%`와 홈 폴더가 격리된 다른 자리로 바뀐다. 네트워크와 프로그램 실행은 막지 않는다고 한다. [지금은 꺼져 있는 것이 기본](https://support.modrinth.com/en/articles/18689688-understanding-sandboxing)이고, 앞으로 모두 켤 생각이라고 한다.

## 사실: 커스포지

- **실행 파일.** 마인크래프트 모드에 대한 글에서 허락도 금지도 찾지 못했다. 가까운 글은 셋이다.
  - [파일 검사 오류](https://support.curseforge.com/support/solutions/articles/9000210425-curseforge-file-processor-errors-per-game)(2024-02-28): 압축 파일 안에 막아 둔 것이 있으면 "Archive contains blacklisted files, extensions or directories"로 거절한다. 모드 파일도 이 검사를 거친다. 목록은 나와 있지 않다.
  - [게임 회사용 안내](https://docs.curseforge.com/docs/capabilities/moderation/overview/): 자동 검사에 "Verifying the absence of executable/runnable files (e.g., .exe/.sh/.bat)"가 있다. 게임 회사가 자기 게임에 붙이는 서비스의 글이라, 마인크래프트에도 그대로인지는 적혀 있지 않다.
  - [모드 심사 과정](https://blog.curseforge.com/our-mod-approval-process/)(2024-05-08): 마인크래프트 모드 파일은 모두 자바 코드로 되돌려 자동으로 살피고, 의심스러우면 거절하거나 사람이 본다.
- **밖에서 받기.** [심사 정책](https://support.curseforge.com/support/solutions/articles/9000197279)(2026-10-22 고침)에 "External download links for files are not allowed."가 있다. 설명은 이 한 줄뿐이다. 모드가 돌면서 다른 프로그램을 받는 것은 말하지 않는다.
- **AI.** 같은 정책의 AI 항목은 모드를 잘못 보여 줄 수 있는 소개 그림만 다룬다. AI가 쓴 코드에 대한 마인크래프트 규칙은 찾지 못했다.
- 이름에 게임 이름을 넣지 않는다. 이름은 영어로 하고, 설명은 영어가 먼저 와야 한다. 새 파일마다 바뀐 점을 적는다.
- [제작자 약관](https://legal.overwolf.com/docs/curseforge/mod-authors-terms/)(2025-08-05): 필요한 권리를 모두 가져야 하고, 쓴 오픈소스의 표시를 넣어야 하고, 해로운 코드가 없어야 한다. 받아 줄지는 오버울프가 마음대로 정한다. 올리면 고치고 광고에 쓰는 것까지 넓은 이용 허락을 준다.
- 서명, 소스 공개, 똑같이 다시 만들 수 있는 빌드를 요구하는 글은 찾지 못했다.

## 에이전트의 풀이 (사실이 아니라 생각)

- **모드린스.** 규칙을 글자 그대로 읽으면 지금의 테서랙트는 공개 목록에 오르기 어렵다. 사람은 무엇을 만들지 정하고 고르는 일을 했다. 하지만 규칙은 "사람이 만든 코드나 그림이나 글"을 따진다. 숨기고 올리는 것은 규칙 위반이고, 계정이 막힐 수 있으므로 권하지 않는다.
- **커스포지.** AI 규칙은 걸리지 않아 보이지만 실행 파일이 자동 검사에 걸릴 가능성이 크다. 올리기 전에 지원 창구에 물어보는 것이 가장 싸다.
- **가장 막히지 않는 길.** 깃허브에 소스를 공개하고, 자동 빌드(GitHub Actions)로 만든 모드 파일과 지문(SHA-256)을 같이 올리는 것이다. 모드린스와 커스포지가 요구할 만한 증거도 이것으로 생긴다. 나중에 두 곳에 올릴 때 그대로 쓴다.
- **실행 파일을 빼는 길.** 모드 파일에서 코어를 빼고 따로 받게 하면 파일 검사는 피할 수 있다. 대신 "모드 파일 하나만 넣으면 된다"는 약속이 깨지고, 밖에서 받는 프로그램이 하나 더 늘어 의심을 더 살 수 있다. 권하지 않는다.
- **소개 글에 꼭 쓸 것.** 게임 옆에서 따로 된 프로그램을 켠다는 것, 뒤에서 게임을 하나 더 켠다는 것, 첫 영상 때 ffmpeg를 어디서 받는지, 같은 컴퓨터 안에서만 접속을 받는다는 것. 모드린스에서는 "External System Interactions" 표시도 한다.
- **모드린스 앱의 격리 기능이 켜지면 AI 쪽이 끊길 수 있다.** 게임이 쓰는 Teseract 폴더가 격리된 자리로 옮겨져서, 밖에서 켠 `teseract mcp`가 다른 폴더를 보게 된다. 시험해 보지 않았다. 안내서에 적고, 공개 전에 한 번 시험할 일이다.
- **돈.** 무료로 나누는 것은 문제가 없다. 두 사이트의 보상 프로그램으로 돈을 받는 것이 EULA의 "돈을 벌려고 하지 말 것"과 어떻게 맞는지는 어느 글에도 없었다. 받지 않으면 생각할 것도 없다.
- **이름.** "Teseract"에는 마인크래프트라는 말이 없어서 이름 규칙에 걸리지 않는다. 설명에는 "Teseract, a recording and camera mod for Minecraft"처럼 쓴다. 연락처는 디스코드 말고 메일 주소가 하나 필요하다.

## 주인이 공개를 정할 때 고를 것

지금 정하지 않아도 된다. 첫 판에는 공개가 들어 있지 않다.

1. 어디에 올리나: 깃허브만, 깃허브와 커스포지, 모드린스에는 물어보고 정하기
2. 소스를 누구에게나 공개하나, 심사하는 사람에게만 보여 주나
3. 연락처로 쓸 메일 주소
