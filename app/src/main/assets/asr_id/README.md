---
license: mit
language:
- id
metrics:
- wer
pipeline_tag: automatic-speech-recognition
datasets:
- espnet/yodas2
- mozilla-foundation/common_voice_17_0
- google/fleurs
- indonesian-nlp/librivox-indonesia
---
## Sherpa-ONNX Streaming Zipformer2 ID
Sherpa-ONNX Streaming Zipformer2 ID is a streaming automatic speech recognition model trained by YODAS2, Common-Voice, FLEURS and LibriVox dataset.

## WER
All results are used with greedy-search decoding
|Dataset|WER|
|-------|---|
|[YODAS](https://huggingface.co/datasets/espnet/yodas2) |11.90|
|[Common-Voice](https://huggingface.co/datasets/mozilla-foundation/common_voice_17_0)|11.58|
|[FLEURS](https://huggingface.co/datasets/google/fleurs)|8.96|
|[LibriVox-ID](https://huggingface.co/datasets/indonesian-nlp/librivox-indonesia)|6.79|
|Average|9.81|

To use the model, refer to [sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/index.html) docs.