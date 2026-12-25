#include <MNN/Interpreter.hpp>
#include <MNN/Tensor.hpp>
#include <jni.h>
#include <unistd.h>
#include <memory>
#include <string>
#include <cmath>

namespace {
using namespace MNN;
constexpr int count = 13461;
struct Engine {
    int fd = -1;
    std::unique_ptr<Interpreter> net;
    Session* session = nullptr;
    Tensor* input = nullptr;
    Tensor* output = nullptr;
    bool verified = false;
    ~Engine() {
        net.reset();
        if (fd >= 0) close(fd);
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sonneto_naitoolandroid_NativePixai_open(JNIEnv* env, jobject, jbyteArray plan, jint fd) {
    {
        std::unique_ptr<Engine> engine(new Engine());
        auto& e = *engine;
        e.fd = dup(fd);
        if (e.fd < 0) return 0;
        jsize size=env->GetArrayLength(plan);
        auto bytes=env->GetByteArrayElements(plan,nullptr);
        if(!bytes) return 0;
        e.net.reset(Interpreter::createFromBuffer(bytes,size));
        env->ReleaseByteArrayElements(plan,bytes,JNI_ABORT);
        if(!e.net) return 0;
        std::string path="pixai:"+std::to_string(e.fd);
        e.net->setExternalFile(path.c_str());
        ScheduleConfig config;
        config.type=MNN_FORWARD_OPENCL;
        config.mode=MNN_GPU_TUNING_NONE | MNN_GPU_MEMORY_BUFFER;
        BackendConfig backend;
        backend.precision=BackendConfig::Precision_High;
        config.backendConfig=&backend;
        e.session=e.net->createSession(config);
        if (!e.session) return 0;
        e.input=e.net->getSessionInput(e.session,"input");
        if(!e.input) return 0;
        e.net->resizeTensor(e.input,{1,3,448,448});
        e.net->resizeSession(e.session);
        int backends[16]={};
        e.net->getSessionInfo(e.session,Interpreter::BACKENDS,backends);
        if(backends[0]!=MNN_FORWARD_OPENCL) return 0;
        e.net->releaseModel();
        e.output=e.net->getSessionOutput(e.session,"prediction");
        if(!e.output || e.output->elementSize()!=count) return 0;
        return reinterpret_cast<jlong>(engine.release());
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_sonneto_naitoolandroid_NativePixai_score(JNIEnv* env, jobject, jlong handle, jobject input) {
    {
        auto& e=*reinterpret_cast<Engine*>(handle);
        if(env->GetDirectBufferCapacity(input)!=3*448*448) return nullptr;
        auto data=env->GetDirectBufferAddress(input);
        if (!data) return nullptr;
        Tensor host(e.input,Tensor::CAFFE);
        memcpy(host.host<float>(),data,3*448*448*sizeof(float));
        e.input->copyFromHostTensor(&host);
        if (!e.verified) {
            int ops=0, gpu=0;
            auto before=[](const std::vector<Tensor*>&,const OperatorInfo*){return true;};
            auto after=[&](const std::vector<Tensor*>& ts,const OperatorInfo*){
                ++ops;
                if(!ts.empty() && ts[0]->deviceId()) ++gpu;
                return true;
            };
            if(e.net->runSessionWithCallBackInfo(e.session,before,after,true)!=NO_ERROR || !gpu || gpu!=ops) return nullptr;
            e.verified=true;
        } else if(e.net->runSession(e.session)!=NO_ERROR) return nullptr;
        Tensor result(e.output,Tensor::CAFFE);
        e.output->copyToHostTensor(&result);
        auto scores=result.host<float>();
        for (int i=0;i<count;++i) if(!std::isfinite(scores[i]) || scores[i]<0 || scores[i]>1) return nullptr;
        jfloatArray out=env->NewFloatArray(count);
        if(out) env->SetFloatArrayRegion(out,0,count,scores);
        return out;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_sonneto_naitoolandroid_NativePixai_close(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Engine*>(handle);
}
