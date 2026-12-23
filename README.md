# pickycut — 골프 영상, 고르기만 하면 알아서 완성

**pickycut** 은 골프 스윙 영상을 폰 혼자서 편집하는 무료 안드로이드 앱입니다(비상업용).
영상만 고르면 공 맞는 소리를 찾아 앞뒤만 남기고, 맞는 순간을 느리게 보여 주고,
제목·말 자막·음악을 넣어 갤러리에 저장합니다. 서버도 가입도 필요 없습니다.

글씨를 크게, 단추를 적게 — 60~70대 골퍼가 혼자 쓸 수 있게 만들었습니다.

> 만든 곳: **kjjaipet**
> 전부 **Claude Code** 와 함께 만들었습니다 — 사람은 말로 시키고, AI 가 코드를 짜고, 폰에서 직접 시험했습니다.

## 무엇을 하나요

- **알아서 완성** — 영상 하나 고르면 끝. 공 맞는 소리(타구음)로 임팩트를 찾아 자르고, 느리게, 제목, 자막, 음악, 저장까지.
- **골프 전용** — 공 맞는 순간 찾기, 임팩트 슬로우, 스윙 구간 자르기.
- **직접 편집도 가능** — 자르기·나누기·빠르기·글자·스티커·음악·목소리 녹음·말 자막·배경 지우기·흔들림 잡기.
- **폰 혼자 처리** — 편집과 굽기는 구글 Media3 Transformer 로 폰 안에서 합니다.

## English

**pickycut** is a free, on-device Android video editor for golf swings.
Pick one clip and it finds the impact by the sound of the ball strike, trims around it,
slows down the impact, adds a title, speech captions and music, and saves to the gallery —
no server, no account. Big text and few buttons, designed for golfers in their 60s and 70s.

Built entirely with **Claude Code** by **kjjaipet**.

## 내려받기 / Download

- [Releases](../../releases/latest) 에서 `pickycut_v2.6.1.apk` 를 받아 폰에 깝니다. 안드로이드 10 이상.
- 스토어 밖에서 받는 앱이라 설치할 때 폰이 "출처를 알 수 없는 앱" 안내를 띄웁니다.
- Get the APK from [Releases](../../releases/latest). Android 10 or later.

## 짓는 법 / Build

- Android Studio (JDK 17, compileSdk 34, minSdk 29) 로 이 폴더를 열고 `app` 을 실행합니다.
- 화면은 `app/src/main/assets/local.html` (WebView), 영상 처리는 `app/src/main/java/kr/easyedit/app/*.java` 입니다.
- 서명 열쇠는 저장소에 없습니다. release 를 서명하려면 `../../keys/easyedit_release.properties` 를 직접 만드세요.

## 쓴 부품 / Libraries

- androidx.media3 (Apache-2.0)
- Google ML Kit Selfie Segmentation

## 허락 / License

**비상업용만** — 개인이 쓰고, 고치고, 나눠 주는 것은 자유입니다. 돈 받고 팔거나 회사 상품에 넣는 것은 안 됩니다.

Noncommercial use only — [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0). Commercial use requires written permission from kjjaipet.

별(⭐)을 눌러 주시면 큰 힘이 됩니다.
