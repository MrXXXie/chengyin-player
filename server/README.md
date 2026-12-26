# 可选本地元数据候选服务

使用 Python 3.11+ 标准库。运行 `python -B test_metadata.py` 可离线自测。运行 `python metadata.py` 在本机回环地址的 8792 端口监听。仅当设置 MB_CONTACT 为有效应用联系方式后才能请求 MusicBrainz。未接入手机，未部署到网络。单进程设计，不能直接暴露给公网。

POST /v1/candidates 使用 application/json，请求最多 4096 字节。仅 title 必填，artist、album、durationMs 可选。禁止路径或文件字段，不接受上传、指纹和 URL。

```json
{"title":"LocalAudioProbe","artist":"Test","durationMs":6000}
```

200 响应的 candidates 数组最多五条，包含 title、artist、album、mbid、confidence 和 source。评分比较标题、艺人、专辑和时长，分值只作排序参考。空数组表示无候选。400 表示输入无效，429 需稍后重试，503 表示服务不可用。客户端应始终保留本地结果。

进程内缓存最多 128 条，十分钟过期。外部请求间隔至少 1.1 秒，禁用请求日志。实际外部署需另行确认访问控制、删除策略、限流、TLS、运维和 [MusicBrainz API 使用要求](https://musicbrainz.org/doc/MusicBrainz_API)。不代理音乐或图片。

## v1.2.2 可选客户端

设置中输入受信任的 HTTPS 根地址并启用后生效，客户端在根地址后追加 /v1/candidates。响应中还需提供 durationMs。仅回环地址的 Python 服务没有直接公网访问能力。客户端不接受明文 HTTP。未部署，未启用指纹。
