# 함께 배포하는 라이브러리

`dist/kit.jar`에는 아래 라이브러리가 함께 들어 있다. 각 라이선스 원문과 NOTICE는 jar 안의 `META-INF/`에 있다.

| 라이브러리 | 버전 | 라이선스 |
|---|---|---|
| [picocli](https://github.com/remkop/picocli) | 4.7.6 | Apache License 2.0 |
| [Jackson Databind·Core·Annotations](https://github.com/FasterXML/jackson) | 2.17.2 | Apache License 2.0 |
| [FastDoubleParser](https://github.com/wrandelshofer/FastDoubleParser) (Jackson Core에 포함) | Jackson 2.17.2에 포함된 버전 | MIT License |

의존성 버전을 바꾸면 이 표도 함께 고친다 (`cli/build.gradle`).
