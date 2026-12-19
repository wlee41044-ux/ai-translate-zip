# 작업 규칙

- 기능의 기준은 **SPEC.md**. 기능을 추가·변경하면 SPEC.md도 함께 고치고, 요구사항에 없던 세부를 정하면 "구현 결정 사항"에 적는다.
- 업데이트 호환성: 서명 키(GitHub Secrets `SIGNING_KEYSTORE_B64`·`SIGNING_PASSWORD`, 별칭 `aitz`)·applicationId(`io.github.aitranslatezip`)는 바꾸지 않는다. 키 파일·비밀번호를 저장소·코드·로그에 절대 올리지 않는다.
- 번역 코드 꼬리표는 `[AITZ]` (아카 다운로더의 `[MGTL]` 과 다르게 — 두 앱이 서로의 번역본을 가져가지 않게).
- UI 문구와 README는 한국어.
- 작업 단위마다 커밋하고, GitHub Actions 빌드 성공까지 확인한다.
