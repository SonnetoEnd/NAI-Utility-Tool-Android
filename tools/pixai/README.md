# PixAI v0.9 GPU 后端

普通 APK 构建直接使用仓库里的 arm64-v8a/libMNN.so、pixai.graph 和 pixai_ranges.inc。CPU 使用 ONNX Runtime，GPU 使用 [MNN 3.6.2](https://github.com/alibaba/MNN/releases/tag/3.6.2) OpenCL Buffer。应用对外只认 PixaiFiles.kt 固定 SHA-256 的原版 ONNX 及 CSV。

## 从原始文件复建

1. 在项目下创建 .work/bench。准备 Python 3.11、numpy、MNN 3.6.2 及原版 FP32 model.onnx。以下命令从项目根目录运行，$onnx 需设为绝对路径。转换临时文件只在开发机使用。

```powershell
python -m MNN.tools.mnnconvert -f ONNX --modelFile "$onnx" --MNNModel .work/bench/full.mnn --saveExternalData --bizCode pixai
Push-Location .work/bench
python ../../tools/pixai/weights.py "$onnx"
Pop-Location
```

2. 解压 [MNN 3.6.2 源码](https://codeload.github.com/alibaba/MNN/zip/refs/tags/3.6.2) 至 .work/MNN-3.6.2。该次下载的 ZIP SHA-256 为 62c7a9cee9fcd7efadc306b11f172a6dadc14f7886a8ab1791a4210f9bde6b55。准备 .work/android-ndk-r27d。安装编译工具并生成 JNI 库。

```powershell
python -m pip install --target .work/mnntool cmake==3.31.10 ninja==1.13.2
./tools/pixai/build.ps1
```

3. 构建脚本向临时源码的 FileLoader.cpp 注入 pixai_reader.hpp，并向 CMakeLists.txt 加入 JNI 入口和 C++ 运行库。重新定位项目后需重新解压干净的源码。MNN 许可证在 app/src/main/assets/MNN-LICENSE.txt。图、索引和 JNI 库需要同时更新。
4. 在独立离线测试包 com.sonneto.naitoolandroid.check 的 files/models/pixai-tagger-v0.9-onnx 目录准备原始两文件。用 ProbeActivity 的 mode 参数 pixai、pixaiKeep、pixaiCpuKeep 或 pixaiKeepHold 验证推理、保留和释放。模式 sr 覆盖两个 NCNN 模型及缓存回收。

## 权重读取与隔离

生成器解析 ONNX 初始化量的原始字节位置，将 MNN 外置范围同原值、转置后的矩阵或全零偏置逐块比对。所有范围都匹配后才输出索引和小型执行图。运行时主进程核对两份原始文件，将打开的 ONNX 描述符交给同 UID 的非导出 :tagger 服务。GPU 根据索引按需读取或分块转置，无须写出第二份权重。文件读取失败时仅退出私有反推进程。

MNN 使用 Precision_High，首次推理同时检查 OpenCL 后端和算子的设备端输出。OpenCL 不可用时可回退到 ONNX Runtime。内存保护中止或底层驱动进程退出后不自动重复运行。切换到超分之前释放反推会话，超分的 NCNN 实例独占 Vulkan，卸载时同时销毁设备缓冲池。
