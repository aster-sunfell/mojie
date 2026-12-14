# Third-Party Notices

第三方代码保留各自的版权和许可。墨界的项目许可证仅适用于权利人有权按该条款授权的部分。

## DeepSeek Harness

[笔记校验脚本](scripts/verify-notes.mjs)和[归档脚本](scripts/archive-note.mjs)中的部分代码改编自 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness/tree/5cbf6b8d614020bb10f4c1343b0f26c61a40767f/scripts)。这些上游代码适用以下 MIT 许可。

```text
MIT License

Copyright (c) 2026 DeepSeek

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## OpenFic 工程参考

墨界参考 [OpenFic v0.11.1](https://github.com/syrizelink/OpenFic/commit/fd62cb4942f8f6a080a8421de1ea121ef9fee7fb)（[Apache-2.0](https://github.com/syrizelink/OpenFic/blob/fd62cb4942f8f6a080a8421de1ea121ef9fee7fb/LICENSE)）的 Agent 循环、消息持久化和编辑审阅机制，用 Java 和 React 重新实现。当时的[复用核查](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/reference/reuse-manifest.md)未发现直接复制或逐文件改编的上游源码、图标或素材。详见[参考基线](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/reference/openfic-baseline.json)、[工程映射](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/reference/engineering-map.md)和[运行观察](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/verification/openfic-m0-2026-09-29.md)。
