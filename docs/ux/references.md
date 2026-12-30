# 실제 도구에서 본 것

2026-12-24에 찾아봤다. 편집기 시안(`choice.md`)을 만들기 전에 시간줄, 키프레임, 장면 목록, 첫 실행 화면이 어떻게 생겼는지 본 기록이다.

**읽기 전에.** 어도비 공식 설명서(helpx.adobe.com)는 자동 접속을 막아서 열지 못했다. 그래서 프리미어와 애프터이펙트는 어도비 커뮤니티 글, 책, 강좌 글로 확인했다. 검색 결과에서만 보고 직접 열지 못한 것은 "(직접 못 봄)"이라고 적었다. 플래시백은 Modrinth에 공개된 소개 글과 사진만 봤다. 코드, 파일, 자산은 열지 않았다.

## 한눈에 보기

| 우리가 가져온 것 | 어디서 |
|---|---|
| 화면 짜임: 왼쪽 목록, 가운데 그림, 오른쪽 값, 아래 시간줄 | 프리미어, 다빈치 |
| 키프레임 모양의 뜻: 동그라미는 부드럽게, 마름모는 곧게, 네모는 멈췄다가 | 애프터이펙트 |
| 멈춰 있는 구간은 점선으로 따로 보이기 | 블렌더 |
| 트랙 이름 옆에 "키프레임 추가" | 프리미어, 다빈치 |
| 장면마다 누가 고치는지 이름으로 보이기 | 다빈치, 프리미어 공동 작업 |
| 시각 표시 `00:00:09:30` | 프리미어 (따로 확인한 글은 없음) |

**일부러 다르게 한 것**
- 다빈치와 프리미어의 공동 작업은 남이 잡고 있으면 읽기만 된다. 우리는 막지 않는다. 사람이 키프레임을 끌면 그대로 사람 차례가 된다(`business-rules.md`).
- 키프레임의 값(70°, 0.35배)을 시간줄에 바로 적었다. 다른 도구는 대개 눌러 보거나 그래프를 열어야 값이 보인다.
- 되돌리기 단추에 무엇을 되돌리는지 적었다.

## 겉모습을 다듬으며 다시 본 것 (2026-12-25)

만든 화면을 공개된 사진·문서와 나란히 놓고 고쳤다. 크기, 간격, 색, 누름 상태는 눈대중이 아니라 스펙트럼 2의 공개 값([adobe/spectrum-design-data](https://github.com/adobe/spectrum-design-data), 어두운 테마)이다.

| 가져온 것 | 어디서 봤나 | 우리 화면에서 |
|---|---|---|
| 큰 그림 격자, 그림 아래 이름, 고른 것은 파란 테두리 | 다빈치 프로젝트 관리자([설명서 4쪽](https://ltbits.github.io/davinci-resolve-manuals/DR18/DR18-RM01-DaVinciResolveInterface.pdf)) | 녹화본 목록 |
| 시각은 눈금 위에, 재생 막대 머리는 눈에 띄게, 선은 가늘게. 재생 기호는 시각 옆에 | 프리미어의 새 화면([어도비 공지의 사진](https://community.adobe.com/announcements-732/now-in-beta-new-premiere-pro-spectrum-ui-313820)) | 시간줄. 재생 막대 머리에 시각까지 적어 다른 숫자와 겹치지 않는다 |
| 값 묶음마다 또렷한 제목과 선, 묶음 사이는 넓게 | 다빈치 편집 화면([소개](https://www.blackmagicdesign.com/products/davinciresolve/edit)), 피그마 UI3 | 오른쪽 값, 창 안의 묶음 |
| 파란 단추는 화면에 하나. 나머지는 바탕 없는 조용한 단추 | 피그마 UI3([글](https://www.figma.com/blog/our-approach-to-designing-ui3/)) | "영상 뽑기", "편집하기", "시작" |
| 이름은 굵게, 시각은 그 옆에 흐리게, 한 사람이 이어 한 일은 한 묶음 | 피그마의 댓글 창(같은 글의 사진) | 고친 기록 |
| 기호만 두면 풍선말을 기다리느라 느려진다. 피그마는 섞기 방식을 기호 뒤에 숨겼다가 되돌렸다 | 같은 글 | 누구나 아는 것(재생, 되돌리기, 휴지통, 연필, 폴더)만 기호로 하고 나머지는 글자로 둔다 |
| 글꼴을 깨끗하게, 명암 차이는 크게 | 애프터이펙트 25의 새 화면([소개 글](https://community.adobe.com/t5/after-effects-discussions/the-new-spectrum-ui-in-after-effects-25-0/m-p/14932335), 사진은 없음) | 읽어야 하는 글자는 모두 바탕과 4.5 대 1 이상. `ThemeTest`가 지킨다 |

**쓰는 값.** 제목 18, 글 14, 작은 글 12. 단추 높이 32(작은 것 24~28), 모서리 6(그림과 창은 8~10), 간격 4·8·12·16·24. 파란 단추는 blue-800이고 가리키거나 누르면 blue-700. 보조 글자는 gray-700, 못 쓰는 것은 gray-500. 움직임은 0.1초이고, 시스템에서 움직임을 줄였으면 없다. 기호는 스펙트럼 2 작업 아이콘이다(`scripts/make-icons.py`).

**일부러 다르게 한 것.** AI가 고친 키프레임을 통째로 주황색으로 칠하지 않는다. 키프레임은 트랙의 색이고 AI의 것은 얇은 주황 테두리만 있다. 고른 것이 늘 가장 세다(흰색과 파란색).

## 값 창과 슬라이더를 만들며 본 것 (2026-12-27)

어도비 설명서는 여전히 자동 접속을 막는다. 어도비 것은 모두 검색 결과에 나온 글로만 봤다(직접 못 봄). 다빈치 설명서는 블랙매직의 글을 옮겨 둔 다른 곳에서 읽었다([12.5판](https://ltbits.github.io/davinci-resolve-manuals/DR12/DR12-RM-19.pdf), [21판 인스펙터](https://docs.imaster.org/davinci-resolve-21-manual/part-6-edit/ch.-44-using-the-inspector-in-the-edit-page), [21판 퓨전](https://docs.imaster.org/davinci-resolve-21-manual/part-8-fusion-fundamentals/ch.-69-editing-parameters-in-the-inspector)).

| 가져온 것 | 어디서 봤나 | 우리 화면에서 |
|---|---|---|
| 슬라이더 바로 옆에 숫자. 숫자도 끌 수 있고 써넣을 수 있다 | 다빈치 | 한 줄에 이름, 슬라이더, 숫자 |
| 슬라이더의 범위와 값의 한도는 다른 것이다. 범위 밖도 써넣을 수 있다 | 애프터이펙트의 값 창([사용자 글](https://creativecow.net/forums/thread/customizing-a-slider-control-rangeae/), 직접 못 봄), 다빈치 퓨전 | 손잡이가 화살표로 바뀌어 밖에 있다고 알린다. 퓨전처럼 막대의 범위를 늘리지는 않는다. 같은 자리가 늘 같은 값이어야 손이 익는다 |
| 천천히 끌기 | 애프터이펙트는 Ctrl로 열에 하나([단축키](https://helpx.adobe.com/after-effects/using/keyboard-shortcuts-reference.html), 직접 못 봄) | 이미 쓰던 Alt |
| 묶음 이름 왼쪽에 켜고 끄는 단추, 줄 끝에 키프레임 마름모. 지금 자리에 있으면 색이 찬다 | 다빈치 | 꾸미기의 줄. 다빈치는 주황이지만 우리 주황은 AI라서 파랑이다 |
| 키프레임이 생긴 뒤에는 다른 자리에서 값을 바꾸면 키프레임이 저절로 생긴다 | 다빈치, 애프터이펙트 | 꾸미기에서 둘부터 그렇다. 하나일 때는 설정이다. 처음 쓰는 사람이 까닭 모를 키프레임을 만들지 않는다 |
| 여러 개를 골랐을 때 값이 다르면 숫자 대신 표시 | 다빈치 | "여러 값", 속이 빈 손잡이 |

**일부러 다르게 한 것**
- 아무것도 안 골랐을 때 다빈치는 "볼 것이 없다"고, 프리미어는 "고른 클립이 없다"고만 한다. 우리는 그 자리에 장면과 꾸미기를 둔다.
- 프리미어와 애프터이펙트는 스톱워치를 끄면 키프레임이 모두 지워진다(직접 못 봄). 우리는 꺼도 남는다.

**초록.** #00B140(0, 177, 64)은 초록 천의 색으로 널리 적혀 있지만([스튜디오바인더](https://www.studiobinder.com/blog/green-screen-color-code/), 직접 못 봄) 공식 표준은 아니다. 어도비의 [크로마키 소개](https://www.adobe.com/be_en/creativecloud/video/discover/what-is-chroma-key.html)에는 숫자가 없다.

## 곡선과 속도를 다루는 법 (2026-12-27)

어도비와 블렌더의 설명서 누리집은 자동 접속을 막았다(403). 어도비 것은 검색이 보여 준 공식 페이지의 글이고(직접 못 봄), 블렌더 것은 공개된 설명서 원문, 다빈치 것은 검색이 보여 준 공식 PDF의 글이다(직접 못 봄). 코드는 보지 않았다.

| 도구 | 어떻게 하나 | 어디서 |
|---|---|---|
| 애프터이펙트 | 그래프가 둘이다. 값 그래프와 속도 그래프. 속도의 손잡이는 위아래가 속도, 좌우가 그 속도가 미치는 길이(influence)다. "Easy Ease"는 속도 0에 길이 33.33%이고 들어올 때만, 나갈 때만 하는 것도 있다 | [Apply and control speed changes](https://helpx.adobe.com/after-effects/desktop/animate-in-after-effects/speed-between-keyframes/speed.html) (직접 못 봄) |
| 프리미어 | 효과마다 값 그래프와 속도(velocity) 그래프. 손잡이는 위로 끌면 빨라지고, 좌우로 끌면 이웃 쪽으로 미치는 길이가 바뀐다. 오른쪽 클릭으로 Ease In, Ease Out | [Adjust effect speed](https://helpx.adobe.com/premiere/desktop/add-video-effects/control-effects-and-transitions-using-keyframes/adjust-effect-speed.html), [Change interpolation](https://helpx.adobe.com/premiere/desktop/add-video-effects/control-effects-and-transitions-using-keyframes/change-keyframe-interpolation-method.html) (직접 못 봄) |
| 다빈치 리졸브 | 곡선 편집기 제목 줄의 단추로 고른 키프레임 여럿을 한 번에 천천히 출발, 멈춤, 둘 다로 바꾼다. 클립의 속도는 100%인 평평한 선이고, 선을 올리면 빨라진다 | [20 New Features Guide](https://documents.blackmagicdesign.com/SupportNotes/DaVinci_Resolve_20_New_Features_Guide.pdf), [18 설명서 6부](https://ltbits.github.io/davinci-resolve-manuals/DR18/DR18-RM06-EditingEffectsAndTransitions.pdf) (직접 못 봄) |
| 블렌더 | 손잡이마다 시간과 값을 숫자로도 고친다. 곡선은 뒤로 돌아가지 못하고 언제나 오른쪽으로 간다. 잇는 방법은 지금 키프레임과 다음 것 사이의 것이다 | [F-Curve](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/graph_editor/fcurves/introduction.rst), [값 칸](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/graph_editor/fcurves/properties.rst) |

**가져온 것**
- 값 그래프와 속도 그래프를 나누고, 카메라에서는 속도를 먼저 보인다. 속도의 손잡이는 위아래가 속도, 좌우가 길이다(애프터이펙트, 프리미어).
- 손잡이의 길이는 처음에 3분의 1이다(애프터이펙트의 33.33%). "둘 다 천천히"는 Easy Ease와 같은 모양이다.
- 단추 하나로 여럿을 한 번에(다빈치). 손잡이를 숫자로도(블렌더).
- 시간은 뒤로 가지 않는다(블렌더). 우리는 손잡이를 함께 줄여서 지킨다.

**일부러 다르게 한 것**
- 여러 키프레임을 고르고 "둘 다 천천히"를 누르면 처음과 끝만 천천히 한다. 애프터이펙트는 키프레임마다 멈춘다. 카메라가 거쳐 가는 자리마다 멈추는 것은 바라는 일이 아닐 때가 많다.
- 속도는 1초에 몇 블록이 아니라 평균의 몇 배로 저장한다. 화면에는 블록/초로 보인다. 그래서 키프레임을 옮겨도 카메라가 길을 되돌아가지 않는다.
- 카메라의 값 그래프에서 손잡이를 좌우로 끌면 그 값 하나가 아니라 카메라 전체의 때가 바뀐다. 그래서 다른 값도 옅은 선으로 함께 보인다. 애프터이펙트는 자리를 x, y, z로 나누어야 값마다 끌 수 있다(검색으로만 본 것).
- 저절로 정해진 곡선도 손잡이와 함께 보인다. 끌면 그때부터 내가 정한 것이 된다.
- 그래프의 제목에 무엇의 그래프인지와 단위, 읽는 법 한 줄을 늘 적는다. 처음 본 사람이 그래프가 길인지 속도인지 자리인지 알아보지 못했기 때문이다.

## 시간줄의 줄 머리와 여러 키프레임 (2026-12-27)

어도비 도움말(helpx.adobe.com)과 블렌더의 공개 설명서 페이지는 이번에도 자동 접속을 막았고, 다빈치 설명서(PDF)는 너무 커서 열리지 않았다. 그래서 블렌더는 저장소에 있는 설명서 원문을, 프리미어는 어도비의 공지와 글을 직접 열어 봤고, 나머지는 검색 결과의 요약만 봤다("직접 못 봄").

| 가져온 것 | 어디서 봤나 | 우리 화면에서 |
|---|---|---|
| 켜고 끄기, 잠그기가 줄 머리에 늘 있다 | 프리미어의 줄 머리에는 출력 켜기와 잠그기가 처음부터 있다([어도비 강좌](https://www.adobe.com/learn/premiere-pro/web/timeline-track-controls-premiere-cc), 직접 못 봄) | 눈과 자물쇠. 모든 줄에서 같은 자리다. 꺼진 줄은 줄 전체가 회색이다 |
| 끄면 "없는 것처럼" 움직이고, 잠그면 못 고친다 | 블렌더: Mute는 "makes the animation behave as though it doesn't exist", Lock은 "Prevent the curve from being edited"([설명서 원문](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/graph_editor/channels/introduction.rst)) | 뜻이 같다. 다만 잠금은 이 편집기에만 있고 AI와 되돌리기는 막지 않는다 |
| 이것만 보기 | 블렌더의 별: "Mutes all other tracks … so that only this track contributes"([원문](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/nla/tracks.rst)). 애프터이펙트의 Solo는 미리보기와 뽑은 영상에 모두 걸린다(직접 못 봄) | "이것만" 단추. 여럿을 함께 고를 수 있고 Alt를 누르면 하나만 남는다 |
| 앞뒤 키프레임으로 가는 화살표가 키프레임 단추의 양옆에 | 애프터이펙트와 프리미어의 키프레임 이동 단추(직접 못 봄) | 같은 자리에 두었다. 더 갈 곳이 없으면 못 누른다 |
| 줄 높이를 바꾼다 | 프리미어는 줄 머리를 두 번 눌러 두 높이를 오간다(직접 못 봄) | 줄의 아래 가장자리를 끌거나 Alt와 휠. 가장자리를 두 번 누르면 처음 높이다. 높은 줄에는 카메라처럼 값이 여럿인 키프레임의 숫자도, 옆 키프레임까지 자리가 있으면 보인다 |
| 고른 키프레임들의 끝을 끌어 간격을 함께 늘인다 | 애프터이펙트는 Alt를 누르고 맨 끝 키프레임을 끈다: "Always select the edge-most keyframe"([어도비 커뮤니티의 답](https://community.adobe.com/questions-529/trying-to-stretch-keyframes-to-be-longer-and-in-proportion-60789)). 블렌더는 재생 막대를 가운데로 늘인다([원문](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/dope_sheet/editing.rst)) | 여럿을 고르면 눈금 위에 파란 막대와 두 손잡이가 보인다. 키를 외우지 않아도 되고, 끄는 동안 몇 초가 몇 초가 되는지 나온다 |

**일부러 다르게 한 것**
- "이것만"은 영상에 걸리지 않는다. 애프터이펙트처럼 하면 켜 둔 것을 잊고 영상을 뽑는다. 대신 켜져 있는 동안 그림 바로 아래에 노란 글과 "모든 줄 보기"가 있다.
- "S", "M" 같은 한 글자 단추를 쓰지 않는다. 소리 편집을 해 본 사람만 안다.
- 다빈치와 프리미어에는 줄마다 다른 높이가 있다. 우리는 모든 줄이 같은 높이다. 줄이 몇 개 안 되고, 하나씩 맞추는 일이 더 번거롭다.

### 편집하는 사람이 당연히 되리라 여기는 것

실제 편집기에서 마우스와 키로 하나씩 해 봤다(`EditorTest`의 `rows`, `many`, `keyframes`). 자주 쓰는 차례다.

| 하는 일 | 전에는 | 지금 |
|---|---|---|
| 상자로 여럿 고르기 | 됨. 여러 줄도 된다 | 그대로. 잠근 줄은 빠진다 |
| 고른 것을 여러 줄에 걸쳐 함께 옮기기 | 됨 | 그대로 |
| 다른 것에 달라붙기 | 됨: 재생 막대, 모든 줄의 키프레임, 마커, 시작과 끝 | 그대로. 안 붙게 하는 키는 Alt에서 Ctrl·⌘로 바꿨다. Alt는 프리미어처럼 복사다 |
| 복사, 잘라내기, 붙여넣기 | 됨. 여러 줄도, 다른 장면에도 된다 | 그대로 |
| 한 장씩 밀기 | 없음. 숫자를 고쳐야 했다 | Alt+←→로 한 장, Shift를 더하면 다섯 장 |
| 복사해 끌기 | 없음. 복사하고 옮겨 가서 붙여야 했다 | Alt를 누르고 끈다 |
| 간격 늘이기 | 없음 | 눈금 위의 손잡이 |
| 고른 것에 맞춰 보기 | 없음. 휠로 맞춰야 했다 | Shift+Z. 한 번 더 누르면 전체 |
| 줄의 앞뒤 키프레임으로 | 켜진 모든 줄의 것으로만 갔다 | 줄마다 화살표 |

## 프리미어 프로

### 단축키를 맞춘 것 (2026-12-28)

어도비의 표는 자동 접속을 막아서(403) 검색 결과에 나온 줄로 봤다. "봄"은 어도비의 글에서 그 줄을 본 것, "못 봄"은 남의 글이나 기억이다.

| 프리미어 | 키 | 봄? | 우리 |
|---|---|---|---|
| Shuttle Left, Stop, Right | J, K, L | 봄([표](https://helpx.adobe.com/mena_en/premiere-pro/using/keyboard-shortcuts.html)) | 같다 |
| Shuttle Slow Left, Right | Shift+J, Shift+L | 봄(같은 표) | 같다. 0.25배, 또 누르면 0.5배 |
| J, L을 거듭 누를 때의 빠르기 | 1, 2, 4, 8 | 못 봄 | 1, 2, 4, 8배. 반대쪽 키는 먼저 느려지게 한다 |
| K를 누른 채 J, L | 한 장씩, 누르고 있으면 천천히 | 못 봄 | 같다 |
| Step Back, Step Back/Forward Five Frames | ←, Shift+←/→ | 봄([표](https://helpx.adobe.com/au/premiere-pro/using/default-keyboard-shortcuts-cc.chromeless.html)) | 같다. 1초씩은 Shift+쉼표, 마침표로 옮겼다 |
| Go to Previous, Next Edit Point | ↑, ↓ | 봄 | 앞뒤 키프레임 |
| Mark In, Out / Go to In, Out | I, O / Shift+I, Shift+O | 봄([표](https://helpx.adobe.com/premiere/desktop/get-started/keyboard-shortcuts/default-keyboard-shortcuts.html)) | 같다 |
| Clear In, Out, In and Out | Ctrl+Shift+I, O, X. 맥은 Opt+I, O, X | 봄 | 둘 다 된다 |
| Go to Next, Previous Marker | Shift+M, Ctrl+Shift+M | 봄 | 같다 |
| Export Media | Ctrl+M | 봄(CS6의 표) | 내보내기 창 |
| Nudge Clip Selection Left, Right Five Frames | Alt+Shift+←, → | 못 봄(남의 글에만) | 고른 키프레임을 다섯 장. 전에는 열 장이었다 |
| Add Marker, Play-Stop Toggle, Home, End | M, 스페이스 | 못 봄 | 같다 |
| Zoom In, Out, To Sequence | =, -, \ | 못 봄 | 같다 |

**일부러 남긴 것.** C(현재 화면으로 키프레임 추가), V(장면과 자유 카메라), 쉼표와 마침표(한 틱)는 프리미어에서 다른 일을 한다. 이미 쓰던 사람의 손을 바꾸지 않으려고 두었다. 재생 속도(J, L이던 것)는 [와 ]로 갔다. 바꿔 둔 키는 그대로 남는다.

**뒤로 재생.** 세상은 뒤로 돌 수 없다. 시작점에서 다시 만들어 뛸 뿐이고, 뛸 때마다 땅을 새로 지어서 잠깐 하늘만 보인다. 그래서 `ScenePlayer`는 멈춰 있는 세상 안에서 카메라와 플레이헤드만 매끄럽게 옮기다가 가끔 세상을 뛰게 한다. 뛴 뒤 땅이 다 있을 때까지 편집기는 앞의 온전한 그림을 그대로 보여 주고 카메라도 기다린다. 뛰는 데 걸린 만큼은 다시 미끄러진다. 편집기를 숨기면 앞 그림을 보여 줄 데가 없어서 세상은 서 있고 카메라만 간다. 멈추면 언제나 그 순간이 정확히 나온다. 그동안 소리는 끈다.


- **잘하는 것.** 값마다 스톱워치가 있고, 옆의 화살표로 앞뒤 키프레임을 오가고, 가운데 단추로 넣고 뺀다([강좌](https://photography.tutsplus.com/tutorials/how-to-add-set-keyframes-in-adobe-premiere-pro--cms-107477)). 프로젝트 창은 목록, 그림, 자유 배치로 바꿔 볼 수 있다([책 발췌](https://www.peachpit.com/articles/article.aspx?p=3004578&seqNum=3)). 2024년부터 어도비의 공통 디자인 체계인 스펙트럼을 입혔고 어두운 정도를 고를 수 있다([어도비 공지](https://community.adobe.com/announcements-732/now-in-beta-new-premiere-pro-spectrum-ui-313820)).
- **처음 쓰는 사람이 걸리는 것.** 값 창에는 키프레임이 보이는데 화면은 안 변하는 일이 있었다([질문 글](https://community.adobe.com/t5/premiere-pro-discussions/keyframes-won-t-work/m-p/9394714/highlight/true)). 속도를 바꾸면 다른 효과의 키프레임이 어긋난다는 불만도 있다(직접 못 봄).
- **가져온 것.** 전체 짜임, 시각 표시, 트랙 옆 추가 단추. 시안 "가"의 색과 크기는 프리미어가 쓰는 스펙트럼의 공개된 기본값이다.
- **첫 화면.** 새 프로젝트나 열기를 고르는 홈 화면이 뜬다(직접 못 봄).

## 다빈치 리졸브

- **잘하는 것.** 값 옆의 마름모가 켜지고 꺼지며, 오른쪽 클릭으로 부드럽게 만들기를 고른다. 키프레임 창에서는 값마다 한 줄씩 보인다([래리 조던](https://larryjordan.com/articles/add-and-modify-keyframes-in-davinci-resolve-20/)).
- **처음 쓰는 사람이 걸리는 것.** 마름모가 회색이면 키프레임이 아예 없는 줄 알지만, 지금 자리에만 없다는 뜻이다. 클립을 자르면 바깥쪽 키프레임이 안 보인다([설명 글](https://davinciresolveclub.com/davinci-resolve-keyframes-curve-editor/)). 첫 키프레임을 넣은 뒤에는 값을 만질 때마다 새 키프레임이 저절로 생긴다(래리 조던).
- **함께 고칠 때.** 남이 연 빈과 시간줄은 풀릴 때까지 읽기만 된다([블랙매직](https://www.blackmagicdesign.com/products/davinciresolve/collaboration)). 표시에 마우스를 올리면 누구인지 나온다(직접 못 봄).
- **가져온 것.** 값마다 한 줄, 장면마다 쓰는 사람 표시. 이름은 마우스를 올리지 않아도 늘 보이게 했다.
- **첫 화면.** 프로젝트 관리 창이 먼저 뜬다([설명 글](https://davinciresolve21.com/blog/what-to-do-after-installing-davinci-resolve-before-your-first-project), 믿음은 낮음).

## 블렌더 (도프 시트, 그래프 편집기)

- **잘하는 것.** 키프레임의 색과 크기로 종류를 나누고, 값이 멈춘 구간에는 막대를 그린다([키프레임](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/animation/keyframes/introduction.rst), [도프 시트](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/editors/dope_sheet/introduction.rst)). 도프 시트는 시각만, 그래프 편집기는 값의 곡선까지 다룬다.
- **처음 쓰는 사람이 걸리는 것.** 고른 물체의 키프레임만 보이는 설정이 켜져 있어서 키프레임이 사라진 줄 안다([질문 글](https://blenderartists.org/t/help-timeline-issue-i-cant-find-my-keyframes-no-matter-what-i-do/1525683)). 우리는 트랙을 숨기는 설정을 기본으로 켜지 않는다.
- **가져온 것.** 멈춘 구간을 다르게 그리기.
- **첫 화면.** 처음 켜면 언어, 밝기, 단축키 방식, 스페이스바가 할 일을 한 창에서 묻는다([설명서](https://projects.blender.org/blender/blender-manual/raw/branch/main/manual/getting_started/configuration/defaults.rst)). T17의 첫 안내를 만들 때 참고할 만하다. 다만 우리는 묻지 않고도 바로 쓸 수 있어야 한다.

## 애프터이펙트

- **잘하는 것.** 키프레임 모양만 봐도 움직임을 안다. 마름모는 곧게, 동그라미와 모래시계는 부드럽게, 네모는 멈춤이다([스쿨 오브 모션](https://schoolofmotion.com/blog/after-effects-keyframe-types)). F9 하나로 부드럽게 만든다([설명 글](https://motionist.studio/post/after-effects-graph-editor/)).
- **처음 쓰는 사람이 걸리는 것.** 동그라미 키프레임의 손잡이를 만지면 모르는 사이에 다른 종류로 바뀐다(스쿨 오브 모션). 위치 값은 따로 나누기 전에는 속도 그래프만 나온다(설명 글).
- **가져온 것.** 모양의 뜻. 주인이 이미 아는 것이라 새로 배울 것이 없다. 모양 옆에 말도 함께 적었다.

## 플래시백

[Modrinth 소개](https://modrinth.com/mod/flashback)의 공개 사진 4장만 봤다.

- **보이는 것.** 그림이 위에 크게, 시간줄이 아래에 있고, 오른쪽에 화면 요소를 켜고 끄는 창이 있다. 줄마다 더하기, 빼기, 켜고 끄기 단추가 붙는다. 키프레임은 동그라미와 마름모다. 카메라가 지나갈 길을 게임 안에 점선으로 그린다.
- **아쉬워 보이는 것.** 단추가 작은 기호라 뜻을 외워야 한다. 키프레임의 값이 시간줄에 안 보인다. 글이 작다. 사진에서 받은 느낌이고 켜서 써 본 것은 아니다.
- **가져온 것.** 없다. 그림은 위, 시간줄은 아래인 것은 프리미어 같은 편집 도구가 모두 그렇다. 카메라 길을 그리는 것은 편집기 본체(T16)에서 우리 방식으로 다룰 일로 남긴다.

## 누가 고치는 중인지 보여 주는 법

- 프리미어는 내가 고칠 수 있으면 초록 연필, 남이 쓰면 빨간 자물쇠를 보인다([안내 글](https://frameone.freshdesk.com/support/solutions/articles/69000799096-premiere-productions-quick-start-guide)).
- 피그마는 함께 있는 사람의 커서와 고른 것을 그대로 보인다([피그마](https://www.figma.com/blog/multiplayer-editing-in-figma/)).
- 우리는 기호 대신 말로 적었다. "AI(claude-code)가 이 장면을 고치는 중"과 "되찾기"를 늘 같은 자리, 시간줄 바로 위에 둔다. AI가 옮긴 키프레임은 같은 주황색이라 무엇이 바뀌었는지 바로 보인다.

## 시안에 쓴 모양과 글꼴

- **시안 "가".** 어도비 스펙트럼 2의 어두운 색, 글자 크기, 단추 높이, 모서리 값([공개 자료](https://github.com/adobe/spectrum-design-data), Apache-2.0). 색은 원본 파일에서 직접 확인했다.
- **시안 "나"(고르지 않아 지움).** 마인크래프트의 단추, 칸, 배경과 염료 색. 게임에 있는 것을 불러 쓰고 우리 파일에는 담지 않았다.
- **글꼴.** 둘 다 프리텐다드([공개 자료](https://github.com/orioncactus/pretendard), OFL 1.1). 한글이 있고 모드에 담아 나눠도 된다.
