# 어려운 고비 다섯 가지: 해 본 결과

2026-12-24. 마크 26.4.1, Fabric Loader 0.20.1, Fabric API 0.170.1, Java 25.
실험 코드는 `mod/spikes`에 있다. 버리는 코드이고 제품에 넣지 않는다. 숫자의 근거는 [evidence.txt](evidence.txt)에 있다.

| 물음 | Vulkan | OpenGL |
|---|---|---|
| 1. 서버 없이 다시 틀고 중간으로 옮기기 | **된다** (맥, 윈도우) | **된다** (맥) |
| 2. 창 없이 셰이더까지 그려 읽기 | **된다**. 창이 아예 없어도 된다 (맥, 윈도우) | **조건부**. 맥은 숨긴 창으로 된다. 윈도우는 못 확인 |
| 3. 소리를 프레임에 맞춰 받기 | **된다**. 오차 0샘플 (맥, 윈도우) | **된다**. 오차 0샘플 (맥) |
| 4. 게임 두 개 동시에, 로그인 정보 없이 | **된다** (맥, 윈도우) | 하나만 켜서 메모리만 쟀다 (맥) |
| 5. 1080p60 넘기기 | **된다**. 공유 메모리 파일을 쓴다 (맥, 윈도우) | 같은 길. 게임에서 꺼내는 것까지 확인 (맥) |

정해 둔 기능 가운데 할 수 없는 것은 없었다. 다만 **윈도우의 OpenGL 뒤쪽 게임**은 길을 아직 못 찾았다(2번). 이것이 끝까지 안 되면 "두 그래픽 방식 모두에서 된다"는 약속에 걸린다.

시험한 컴퓨터: 시험용 맥(M1 Max, 다른 일로 부하 13~18인 상태)과 시험용 윈도우(RTX 5080, 원격 화면이 끊긴 상태). 윈도우에서는 게임 부품을 하나도 받지 않았다. 맥의 것을 복사했고 Gradle은 `--offline`으로 돌렸다.

---

## 1. 서버 없이 다시 틀기

**답: 된다.** 240틱(12초)을 녹화하고, 서버가 없는 새 게임에서 틀었다.

- 차례대로 튼 240틱 중 234틱에서 모든 생물의 자리(0.001블록 안), 주변 블록, 빛, 시각이 녹화 때와 같았다. 다른 6틱의 이유는 아래에 있다.
- 130, 50, 200, 130틱으로 옮긴 뒤의 상태는 네 번 모두 녹화 때와 같았다. Vulkan, OpenGL, 윈도우가 같은 결과다.
- 마지막에 새로 찍은 녹화본에서는 230틱이 같았고, 200틱으로 옮겼을 때 떨어진 물건 하나가 0.0017블록 어긋났다. 녹화본마다 이 정도 차이는 있다.
- 카메라 값(자리, 방향, 시야각)도 소수점 넷째 자리까지 같았다.
- 네더로 옮긴 녹화도 끝까지 틀어졌다. 240틱 중 139틱이 같았다. 다른 틱은 기록에 남긴 앞의 12개만 봤는데, 떨어진 물건 하나가 0.015블록 어긋난 것이 대부분이었다(이유는 아래 `tickCount`). 전체에서 가장 큰 차이는 0.06블록이었고, 네더의 200틱으로 옮겼을 때 빛이 달랐다.
- 그림: [replay-and-jump.png](replay-and-jump.png). 흩날리는 부스러기는 게임이 그때그때 무작위로 만들어서 매번 다르다.

| 잰 것 | 값 |
|---|---|
| 시작 상태 만들기(렌더 거리 8, 패킷 523~591개) | 게임이 도는 줄에서 60~130ms. 데이터 목록 35~100ms, 지형과 생물 모으기 18~24ms, 바이트로 바꾸기 6~15ms |
| 시작 상태 크기 | 압축 전 약 14MB. 12초 녹화까지 합쳐 압축하면 2.3~3.4MB |
| 패킷을 바이트로 바꾸기 | 한 틱에 37~55µs(게임이 도는 줄) |
| 처음 열기 | 한가할 때 약 0.5초, 바쁠 때 2.1초 |
| 처음으로 되돌리기 | 한가할 때 24~45ms, 바쁠 때 75~413ms |
| 빨리 감기 | 한가할 때 1틱에 0.2~0.45ms, 바쁠 때 0.7~3.1ms(생물 약 100마리) |
| 옮긴 뒤 지형이 다 그려질 때까지 | 0.03~0.9초. 컴퓨터가 바쁘면 길다 |

### 어디서 잡나

- **받은 패킷:** `net.minecraft.network.PacketProcessor$ListenerAndPacket.handle()`의 맨 앞. 게임이 패킷을 정말로 처리하는 순간과 순서다. 이때 "지금까지 끝난 틱 수"를 함께 적고, 틀 때는 그 틱의 `Minecraft.tick()` 맨 앞에서 먹인다. 패킷은 늘 틱과 틱 사이에 처리되므로 이렇게 하면 순서가 같다.
  - 같은 클래스를 내장 서버도 쓴다. 렌더 줄인지(`Minecraft.isSameThread()`) 꼭 확인한다.
  - `Connection.channelRead0`(네트워크 줄)에서 잡으면 안 된다. 시작 상태를 만들 때 이미 반영된 패킷과 아직 줄 서 있는 패킷을 가를 수 없다.
  - 네트워크 줄에서 바로 끝나 이 큐에 안 오는 패킷은 우리 시험에서 `ClientboundChunkBatchStartPacket`과 `ClientboundChunkBatchFinishedPacket`뿐이었다. 다시 틀 때 필요 없다.
  - `ClientboundBundlePacket`은 그대로 못 쓴다. `subPackets()`로 풀어서 하나씩 적는다.
- **바이트로 바꾸기:** `GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registryAccess)).codec()`. 싱글플레이도 같은 길이다.
  - 더 가볍게 하려면 `PacketDecoder.decode`에서 원래 바이트를 챙겨 두고 위의 자리에서 틱만 붙이면 된다. **해 보지는 않았다.**
- **시작 상태:** 서버가 새로 들어온 사람에게 보내는 패킷을 클라이언트가 가진 것으로 똑같이 만든다. 코드는 `Snapshot.java`다.
  - 데이터 목록: `RegistrySynchronization.packRegistries(ops, access, Set.of(), ...)`. 넷째 자리를 비워야 내용이 전부 들어간다. 태그는 모든 `Registry.getTags()`에서 직접 만든다.
  - 지형과 빛: `new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null)`이 클라이언트의 청크로도 된다.
  - 생물: `new ServerEntity(null, entity, UpdateInterval.NEVER, false, 빈 Synchronizer)`를 만들고 `sendPairingData(null, 받을 곳)`을 부른다. 종류별 추가 값(던진 사람, 떨어지는 블록 종류), 장비, 능력치, 탈것, 목줄까지 게임이 알아서 만들어 준다.
    - 만든 뒤 `positionCodec`의 기준을 `entity.getPositionCodec().getBase()`로 바꿔야 한다. 이어지는 이동 패킷은 화면의 자리가 아니라 서버가 마지막에 보낸 자리에서 센다.
  - 그 밖에: 로그인, 난이도, 플레이어 목록, 월드 경계, 시각(`ClientClockManager`), 스폰, 비, 틱 빠르기, 청크 중심
- **차원을 옮길 때:** `ClientboundRespawnPacket` 뒤에는 세상이 새로 생기는데, 내가 거기 있다는 패킷은 오지 않는다. `mc.level`이 바뀐 틱에 내 플레이어의 `sendPairingData`를 다시 적어야 한다.

### 어디에 먹이나

코드는 `Replay.java`다.

1. `RegistryDataCollector`에 데이터 목록과 태그를 넣고 `collectGameRegistries(ResourceProvider.EMPTY, ..., false)`로 되살린다.
2. `new Connection(PacketFlow.CLIENTBOUND)`를 `EmbeddedChannel`에 끼운다. 그 앞에 보내는 것을 모두 버리는 처리기를 둔다. 게임은 계속 서버에 말을 걸기 때문이다. 이러면 진짜 네트워크 연결이 생기지 않는다.
3. `ClientPacketListener`를 만들어 `connection.setupInboundProtocol(...)`로 붙인다. 이걸 빼먹으면 `Connection.tick()`이 리스너를 돌리지 않아 불러오는 화면이 끝나지 않는다.
4. 패킷마다 `codec().decode(...)` 뒤 `packet.handle(listener)`를 렌더 줄에서 부른다.

**보는 사람은 따로 둔다.** 로그인 패킷에는 다른 번호와 다른 UUID의 관전자를 넣고, 녹화한 플레이어는 `RemotePlayer`로 세상에 넣는다. 그래서 자유 카메라가 되고 녹화한 사람의 몸도 보인다. 관전자도 플레이어 목록에 넣어야 게임이 관전자로 안다.

**보는 사람에게 주면 안 되는 패킷**은 버린다(목록은 `Replay.VIEWER_ONLY`): 내 자리 옮기기, 체력, 경험치, 인벤토리, 화면 열기, 도전 과제, 카메라, 게임 모드 바꾸기, 접속 끊기 등. `ClientboundRespawnPacket`은 게임 모드를 관전자로 바꿔서 준다.

### 서버가 보내 주지 않는 내 행동

녹화 중 내 번호로 온 패킷은 `SetEntityData`(자세, 불붙음 같은 상태)와 `UpdateAttributes`뿐이었다. 나머지는 직접 잡아야 한다. **서버가 다른 사람에게 보냈을 패킷 모양으로 적으면** 틀 때 따로 할 일이 없다.

| 행동 | 잡는 자리 | 적는 모양 |
|---|---|---|
| 자리, 시선, 몸과 머리 방향, 웅크리기, 달리기, 자세 | 틱이 끝날 때 `LocalPlayer`에서 읽기 | 직접 정한 모양. 이동 패킷으로 적으면 3틱에 걸쳐 미끄러져 늦는다 |
| 든 물건, 갑옷 | 틱이 끝날 때 `getItemBySlot`을 앞 틱과 비교 | `ClientboundSetEquipmentPacket` |
| 팔 휘두르기 | `LivingEntity.swing(hand, animation, boolean)`이 참을 돌려줄 때 | `ClientboundSwingAnimationPacket` |
| 블록 금 | `ClientLevel.destroyBlockProgress` | `ClientboundBlockDestructionPacket` |
| 부서질 때의 부스러기와 소리 | `ClientLevel.levelEvent` | `ClientboundLevelEventPacket` |
| 서버 답보다 먼저 바뀐 블록 | `ClientLevel.setBlock` | `ClientboundBlockUpdatePacket` |
| 내 발소리, 블록 치는 소리, 놓는 소리 | `SoundEngine.play` | `ClientboundSoundPacket` |

- "내 행동"인지는 실행 중인 자리로 가른다. 패킷 처리 중이 아니고, `LocalPlayer.tick`이나 `Minecraft.handleKeybinds` 안이면 내 행동이다. 모닥불 같은 배경 소리는 틀 때 게임이 다시 만들므로 적지 않는다.
- 소리를 `ClientLevel.playSeededSound`에서 잡으면 **발소리와 블록 치는 소리가 빠진다.** 처음에 이렇게 했다가 0개였다.
- 틀 때 내 자리는 `RemotePlayer.tick()` 맨 앞에서 넣는다. 그래야 걷는 동작도 맞는다.

### 걸려 넘어지기 쉬운 것

- **옮긴 뒤 불러오는 화면이 안 닫힌다.** 세상을 멈춰 두면 `LevelLoadTracker`가 돌지 않는다. `listener.tick()`을 직접 부르고 화면을 닫는다.
- **새 지형은 0.75초에 걸쳐 나타나고, 그동안 거기 있는 생물은 아예 안 그려진다.** `options.chunkSectionFadeInTime()`을 0으로 한다. 설정 파일에 남지 않게 한다.
- **시야각과 눈높이는 앞 장면에서 미끄러져 온다.** 옮긴 뒤 `Camera.tick()`을 여러 번 부른다.
- **빛은 쌓아 두고 프레임마다 조금씩 처리한다.** 옮긴 뒤 `ClientLevel.update()`를 여러 번 부른다. 차례대로 틀 때 두 틱의 빛이 달랐던 이유로 본다.
- **첫 1~4틱에 0.2블록까지 어긋날 수 있다.** 미끄러지던 생물을 목적지에 놓기 때문이다. 방향은 1.4도 단위로 깎인다. 화면의 자리와 정확한 방향, 그리고 `tickCount`(떨어진 물건은 이 값으로 4틱마다 움직인다)를 따로 적으면 없앨 수 있다. **해 보지는 않았다.**
- **녹화한 사람의 눈으로 보면 화면 흔들림이 몇 픽셀 다르다.** 걸은 거리가 전해지지 않기 때문이다. 시야를 똑같이 하려면 그 값도 적는다. 블록에 끼었을 때의 검은 화면도 관전자에게는 안 나온다.

### 만들 때 정할 것

- 뒤로 옮기려면 시작 상태부터 다시 감아야 한다. 잰 빠르기로 어림하면 1시간(72,000틱)에 한가할 때 15~30초, 바쁠 때 1~4분이다. **중간 상태를 여러 개 두어야 한다.** 녹화 중에 만들면 그때마다 게임이 수십 ms 멈추니, 녹화가 끝난 뒤 다시 틀면서 만드는 편을 권한다.
- 녹화를 시작할 때 한 번 60~130ms 멈춘다. 데이터 목록은 바뀌지 않으니 미리 다른 줄에서 만들어 둘 수 있다.

### 아직 모르는 것

- 진짜 멀티플레이 서버. 전용 서버를 켜려면 이용 약관 동의(`eula=true`)가 필요해서 하지 않았다.
- 서버 리소스 팩, 잠시 멈췄다 다른 곳에서 잇기, 긴 녹화, 다른 모드의 패킷
- 시작 상태에 아직 안 넣은 것: 팀, 점수판, 보스 체력 막대, 탭 목록 글, 물약 효과, 지도 그림, 이미 부서지던 블록, 이미 나던 긴 소리(음반, 광산 수레)
- 내 행동 중 아직 안 해 본 것: 먹기와 활 당기기, 낚시, 탈것 몰기, 겉날개

---

## 2. 창 없이 셰이더까지 그리기

**답: Vulkan은 창이 아예 없어도 된다. OpenGL은 맥에서 숨긴 창으로 된다.** Iris 1.12.5, Sodium 0.9.4, Complementary Reimagined r5.10.1로 확인했다. 그림: [hidden-window-shaders.png](hidden-window-shaders.png), [no-window-shaders.png](no-window-shaders.png)

| 컴퓨터 | 방식 | 창 | 셰이더 없이 | 셰이더 켜고 |
|---|---|---|---|---|
| 맥 | Vulkan | 숨긴 창 | 된다 | 된다 |
| 맥 | Vulkan | 없음(`offscreen`) | 된다(셰이더 켠 것으로 확인) | 된다 |
| 맥 | OpenGL | 숨긴 창 | 된다 | 된다 |
| 맥 | OpenGL | 없음 | 안 된다 | 안 된다 |
| 윈도우 | Vulkan | 없음 | 된다 | 된다 |
| 윈도우 | OpenGL | 없음 | 안 된다(EGL 없음, 다른 작업자가 확인) | 안 된다 |
| 윈도우 | 둘 다 | 숨긴 창 | 못 확인. 로그인된 화면이 없다 | 못 확인 |

맥에서 숨긴 창으로 도는 동안 0.25초마다 봤다. 맨 앞 프로그램은 계속 Safari였고, 화면에 보이는 자바 창은 0개였다. 게임 쪽에서도 키보드 초점, 마우스 초점, 마우스 붙잡기가 모두 없었다.

### 방법

1. **아무것도 안 하는 화면.** `com.mojang.renderpearl.frontend.FrontendGpuDevice.createSurface`에서 `new FrontendGpuSurface(new NoSurface())`를 돌려준다. `NoSurface`는 `GpuSurfaceBackend`를 빈 내용으로 채운 것이다. **두 그래픽 방식이 함께 쓰는 자리라 한 번만 고치면 된다.** 게임은 평소처럼 자기 그림(`mainRenderTarget`)에 끝까지 그리고, 창으로 옮기는 마지막 일만 사라진다. 그래서 Iris를 따로 맞출 필요가 없었다.
2. **창 숨기기.** 26.4.1은 창을 원래 숨긴 채로 만들고(`Window.createWindow`의 `8232`에 `SDL_WINDOW_HIDDEN`이 들어 있다) 나중에 `Window.show()`로 보여 준다. 그것만 막는다.
3. **창 없애기.** 환경 변수 `SDL_VIDEO_DRIVER=offscreen`. 맥에서는 `MacosUtil.disableCloseWindowMenuItem`도 막아야 한다. 메뉴가 없어서 게임이 꺼진다.
4. **크기.** `Window.refreshFramebufferSize` 뒤에 `framebufferWidth`와 `framebufferHeight`를 원하는 값으로 넣고 `onFramebufferResize`를 막는다. 창 크기나 화면 배율과 상관없이 1920×1080이 나온다.
5. **맥의 Dock.** `RenderSystem.initBackendSystem` 맨 앞에서 `SDL_SetHint("SDL_MAC_BACKGROUND_APP", "1")`
6. **마우스.** `MouseHandler.grabMouse`를 막는다. 안 그러면 월드가 열릴 때 마우스를 붙잡는다.
7. **읽어 오기.** 프레임 끝(`Minecraft.runTick` 끝)에서 `CommandEncoder.copyTextureToBuffer`로 옮기고 `RenderSystem.queueFencedTask`로 다 된 뒤에 읽는다. 두 방식에서 같다. 보통 2~3프레임 뒤에 온다. 그림은 위아래가 뒤집혀 있고 RGBA 순서다. 알파 값은 믿지 말고 255로 채운다.

**권하는 길:** Vulkan은 창 없이, 맥 OpenGL은 숨긴 창으로.

### 조심할 것

- **OpenGL을 못 켜면 게임이 조용히 Vulkan으로 바꿔 켠다.** 맥에서 `offscreen`과 OpenGL을 함께 줬을 때 그랬다. 로그의 `Using graphics backend`나 `getDeviceInfo().backendName()`으로 꼭 확인한다.
- 방식은 실행 인자 `--graphicsBackend VULKAN|OPENGL`로 고를 수 있다. 설정 파일을 안 고쳐도 된다.
- 창으로 내보내지 않으면 프레임을 막아 주는 것이 없다. `enableVsync:false`, `maxFps:260`으로 두고, 일이 없을 때는 직접 쉬게 해야 한다.

### 아직 모르는 것

- **윈도우의 OpenGL.** 숨긴 창이면 될 것으로 보지만 시험하지 못했다. 누군가 시험용 윈도우의 화면에 로그인해 있을 때 `run.sh`의 방식을 그대로 해 보면 된다.
- 윈도우에서 숨긴 창이 작업 표시줄에 나타나는지, 맥 Dock에 아이콘이 정말 안 뜨는지(초점과 창만 쟀다)
- 다른 셰이더 팩, NVIDIA가 아닌 그래픽카드

---

## 3. 소리를 프레임에 맞춰 받기

**답: 된다. 스피커로 나가지 않는다.** OpenAL의 루프백 장치를 쓴다. 60, 121, 200번째 프레임에 같은 소리를 냈더니 셋 다 그 프레임의 첫 샘플에 정확히 떨어졌다(오차 0샘플). 5초를 1.3초 만에 뽑을 때, 16.9초 걸려 뽑을 때, OpenGL, 셰이더, 윈도우에서 모두 같다. 왼쪽과 오른쪽에 둔 소리는 그쪽에서만 났다. 300프레임에 정확히 240,000샘플(5초)이다. 그림: [sound-on-frame.png](sound-on-frame.png)

### 방법

1. `com.mojang.blaze3d.audio.Library.tryOpenDevice`의 `alcOpenDevice`를 `SOFTLoopback.alcLoopbackOpenDeviceSOFT(null)`로 바꾼다.
2. `Library.createAttributes`가 스테레오, 16비트, 48000Hz, HRTF 끔, **제한기 끔(`ALC_OUTPUT_LIMITER_SOFT` = 0)** 을 돌려주게 한다. 제한기를 켜면 모든 소리가 48샘플(1ms) 늦는다. 대신 끄면 큰 소리가 겹칠 때 찌그러질 수 있으니 굽는 쪽에서 다룬다. 실수(float)로 받는 것도 방법이다.
3. 프레임 끝마다 소리 줄(`SoundEngine.executor`)에 일을 넣어 `alcRenderSamplesSOFT(device, buffer, 48000/fps)`를 부르고 기다린다. 그 프레임에 시작된 소리가 모두 앞에 줄 서 있으므로 순서가 맞는다. 프레임당 0.1~0.8ms다.
4. `SoundBufferLibrary.getCompleteBuffer`와 `getStream`이 돌려준 것을 그 자리에서 기다린다. 소리 파일은 다른 줄에서 읽기 때문에 안 기다리면 첫 소리가 늦는다.
5. `SoundEngine.shouldChangeDevice`를 막는다. 루프백은 장치 목록에 없어서 게임이 장치가 사라진 줄 안다.
6. `SoundEngine.calculateVolume`에서 루프백이 열렸을 때만 음량을 1로 본다. 전체 음량이 0이면 게임이 소리를 아예 시작하지 않는다. 설정 파일은 0으로 두었으므로 루프백이 안 열려도 스피커는 조용하다. 배경음악(`SoundSource.MUSIC`)은 여기서 0으로 하면 빠진다.

**시간도 프레임에 맞춰야 한다**(`Clock.java`, `TimerMixin.java`). `Util.setTimeSource`에 "프레임 번호 ÷ fps"를 주고, `DeltaTracker.Timer.advanceGameTime`이 틱 수와 틱 사이 위치를 프레임 번호로 계산하게 한다. 셰이더의 시간도 따라온다. Iris가 `Util.getNanos()`를 읽는다. 느리게 뽑은 마지막 프레임이 빠르게 뽑은 것과 **한 픽셀도 다르지 않았다.** 셰이더를 켜면 207만 픽셀 중 약 1,900개가 조금 달랐다.

### 조심할 것

- `SoundEngine.play` 안의 `getStream`을 `@Redirect`로 바꾸면 Fabric 소리 API와 부딪혀 게임이 꺼진다. 4번처럼 `SoundBufferLibrary`에서 한다.
- 듣는 자리는 그리기 전에 `SoundManager.updateSource`로 정해져서 카메라보다 한 프레임 늦다. 카메라가 순간 이동하는 컷에서는 직접 먼저 맞춘다.
- 소리 종류를 무작위로 고르는 것들이 있어 두 번 뽑으면 배경 소리가 조금 다르다. 자리는 같다.
- 구간 중간부터 뽑으면 그 전에 시작된 긴 소리는 안 난다. 옮길 때는 소리를 끈다(`Sound.muted`).

### 아직 모르는 것

느린 구간과 멈춘 구간의 소리, 음반처럼 긴 소리가 이어지는 구간, 60이 아닌 fps

---

## 4. 게임 두 개 동시에

**답: 된다.** 첫 게임이 월드에서 도는 동안, 첫 게임이 적어 둔 실행 방법에서 로그인 정보를 빼고 폴더와 메모리만 바꿔 두 번째를 켰다. 두 번째가 녹화본을 끝까지 틀었고 첫 게임도 끝까지 돌았다. 맥(Vulkan)과 윈도우(Vulkan)에서 확인했다.

### 실행 방법 기억하기

코드는 `LaunchInfo.java`, 켜는 쪽은 `second.sh`와 `second.ps1`이다.

- 자바 옵션은 `ManagementFactory.getRuntimeMXBean().getInputArguments()`, 클래스 경로는 `java.class.path`, 시작 클래스는 `net.fabricmc.loader.impl.launch.knot.KnotClient`
- 게임 인자는 `FabricLoader.getInstance().getLaunchArguments(true)`. **`--accessToken`과 `--username`을 빼고 준다.** 다른 로그인 관련 인자(`--uuid`, `--xuid`, `--clientId`)는 우리 시험에 없었으니 이름으로 한 번 더 걸러야 한다.
- **로그인 정보를 따로 보관할 필요가 없다.** 다만 게임이 `--accessToken`이라는 인자 자체는 요구한다. 아무 글자나 주면 된다(`none`). `--offlineDeveloperMode`를 주면 모장 서비스에 접속하지 않는다. 시험은 모두 이것을 켜고 했다.
- **맥에서는 `-XstartOnFirstThread`가 위 목록에 안 나온다.** 빼먹으면 `No available video device`로 꺼진다. 직접 더한다.
- `ProcessHandle.current().info().arguments()`는 쓰지 않는다. 윈도우에서는 비어 있고, 맥에서는 로그인 정보가 그대로 들어 있다.
- 윈도우는 명령 한 줄에 클래스 경로가 다 안 들어간다. 인자를 파일에 적어 `java @파일`로 켠다.
- 뒤쪽 게임은 자기 `--gameDir`를 주면 된다. `--assetsDir`와 라이브러리는 같이 읽어도 됐다.

### 메모리

1920×1080 영상 300장을 뽑으며 쟀다. 렌더 거리 8, 모드는 Fabric API뿐이다.

| 상황 | 자바 상한 | 가장 많이 쓴 양 |
|---|---|---|
| 맥 Vulkan | 2G → 384M | 2.9~3.0GB. 상한을 낮춰도 거의 같다 |
| 맥 OpenGL | 2G, 768M | 1.7~1.8GB |
| 맥 Vulkan + 셰이더 | 1G, 512M | 3.2~3.4GB |
| 맥 OpenGL + 셰이더 | 1G | 2.4GB |
| 윈도우 Vulkan | 2G / 1G / 512M | 2.4 / 1.5 / 1.4GB |
| 윈도우 Vulkan + 셰이더 | 1G | 4.0GB |

- 자바가 정말 쓰는 것은 350MB쯤이다. **384MB 상한으로도 됐고 빠르기도 거의 같았다.** 그 아래는 안 해 봤다. 나머지는 그래픽과 게임 밖 메모리라 상한으로 줄지 않는다.
- 권하는 상한은 1GB다. 모드와 리소스 팩이 많으면 더 든다.
- "숨은 게임 한 개에 4GB"라는 기본값은 셰이더를 켠 윈도우에서 딱 찬다. 여유를 두려면 5GB로 보거나 켠 뒤에 재서 고친다. 설정에서 바꿀 수 있다.

### 아직 모르는 것

정식 실행기(마인크래프트 런처, Prism)로 켠 게임에서 실행 방법을 뽑는 것. 이 시험은 우리가 직접 자바로 켠 게임이다. 모드를 많이 깐 게임의 메모리. 진짜 계정의 인자 목록.

---

## 5. 1080p60 화면 넘기기

**답: 공유 메모리 파일에 그림을 두고, 작은 로컬 접속으로 "몇 번 칸에 몇 번째 그림이 있다"만 알린다.** 자바 프로그램 두 개로 쟀다(`frames/FrameBench.java`). 한 장은 8.3MB, 600장씩이고 섞이거나 깨진 그림은 없었다.

| 방법 | 맥: 60장/초일 때 보내는 쪽 | 맥: 최대 | 윈도우: 보내는 쪽 | 윈도우: 최대 |
|---|---|---|---|---|
| **공유 메모리** | **0.98ms** (느린 1%는 6.1ms) | **1,886장/초** | **0.84ms** (3.3ms) | **1,505장/초** |
| 로컬 TCP | 4.60ms (9.7ms) | 683장/초 | 2.57ms (23.3ms) | 389장/초 |
| 유닉스 소켓 | 8.01ms (13.5ms) | 163장/초 | 1.55ms (3.4ms) | 1,351장/초 |

셋 다 60장은 넘긴다. 공유 메모리를 고른 이유는 두 컴퓨터에서 모두 빠르고, 게임이 도는 줄을 가장 적게 붙잡기 때문이다.

진짜 게임에서 그리고, 꺼내고, 공유 파일에 옮기는 것까지 한 빠르기(1920×1080, 소리 포함):

| | 셰이더 없이 | 셰이더 켜고 | 꺼내지 않고 그리기만 |
|---|---|---|---|
| 맥 Vulkan | 232장/초 | 107~110장/초 | 298장/초 |
| 맥 OpenGL | 205장/초 | 85장/초 | 237장/초 |
| 윈도우 Vulkan | 298장/초 | 159~163장/초 | 안 쟀다 |

### 만들 때

- 칸은 3개로 충분했다. 받는 쪽이 "칸을 비웠다"고 답할 때까지 그 칸에 쓰지 않는다. 진짜 게임 시험(`ExportScenario`)은 이 확인 없이 빠르기만 쟀다.
- 자바는 `FileChannel.map`, 그래픽 버퍼에서 바로 `MemoryUtil.memCopy`로 옮긴다. 한 장에 0.3~1.2ms다.
- 끝낼 때는 늦게 오는 마지막 2~3장을 기다린다. 우리 시험은 기다리지 않아 300장 중 297~298장만 받았다. 그래픽 버퍼도 매번 만들지 말고 돌려 쓴다.
- 윈도우는 열려 있는 공유 파일을 지울 수 없다. 두 쪽이 다 닫은 뒤 지운다.
- 받는 쪽이 Rust일 때는 재지 않았다. 같은 파일을 여는 것이라 방식은 같다. 코어는 `unwrap`과 `panic`을 쓰지 않으므로, 파일이 짧아지거나 사라졌을 때의 처리를 정해야 한다.

---

## 윈도우에서 아직 못 확인한 것

- OpenGL 전부(다시 틀기, 숨긴 창, 셰이더, 소리)
- 보이는 화면이 있는 상태에서의 숨긴 창과 초점
- 윈도우에서 녹화하기. 거기서는 맥에서 만든 녹화본을 틀기만 했다. **맥의 녹화본이 윈도우에서 같은 결과로 틀어진다는 것은 확인했다.**
- 다른 윈도우 컴퓨터들

## 다시 해 보기

시험용 맥에서, 저장소 폴더를 기준으로:

```
scripts/remote.sh sync mac
scripts/remote.sh run mac 'mod/fabric-26.4/gradlew -p mod/spikes/game writeLaunch'
scripts/remote.sh gui mac 'mod/spikes/run.sh rec vulkan 2G -Dspike.mode=record' 90
```

결과는 `mod/spikes/build/out/<이름>`에 나온다. `replay`와 `export`는 그 폴더에 `recording.bin`을 먼저 복사해 둔다. 셰이더를 쓰려면 `mod/spikes/build/packs`에 셰이더 팩 zip을 두고 메모리 값 뒤에 `shader`를 붙인다. 윈도우는 `run.ps1` 맨 위의 설명을 본다.
마크의 클래스 이름은 Gradle이 받은 `minecraft-merged-deobf-26.4.1.jar`를 Vineflower로 풀어서 확인했다. 푼 것은 저장소에 넣지 않았다.
