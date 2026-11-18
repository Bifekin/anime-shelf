"""Compare original and fixed Haruka graphs on the same local reference corpus."""
import pathlib,sys,json,time,statistics,importlib.util,argparse
import numpy as np
import onnxruntime as ort

parser=argparse.ArgumentParser();parser.add_argument('root');parser.add_argument('fixed');parser.add_argument('--model');parser.add_argument('--limit',type=int,default=12)
args=parser.parse_args();root=pathlib.Path(args.root).resolve()
spec=importlib.util.spec_from_file_location('bench',root/'benchmark.py');bench=importlib.util.module_from_spec(spec);spec.loader.exec_module(bench)
cases=bench.corpus(bench.vocab())[:args.limit]
inputs=[bench.prep(bench.ASSETS/r['folder']/r['path'],'haruka',np.float32)[None] for r in cases]
all_outputs=[];runs=[]
for name,path in [('original',pathlib.Path(args.model) if args.model else root/'haruka.onnx'),('fixed',pathlib.Path(args.fixed))]:
    opt=ort.SessionOptions();opt.intra_op_num_threads=4;opt.inter_op_num_threads=1
    opt.graph_optimization_level=ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    opt.add_session_config_entry('session.intra_op.allow_spinning','0');opt.enable_mem_pattern=False
    start=time.perf_counter();session=ort.InferenceSession(str(path),opt,providers=['CPUExecutionProvider']);load=time.perf_counter()-start
    input_name=session.get_inputs()[0].name
    session.run(None,{input_name:inputs[0]});outputs=[];durations=[]
    for x in inputs:
        start=time.perf_counter();outputs.append(session.run(None,{input_name:x})[0]);durations.append(time.perf_counter()-start)
    all_outputs.append(np.concatenate(outputs));runs.append(dict(graph=name,load_s=load,median_s=statistics.median(durations),times_s=durations));del session
a,b=all_outputs;pa=1/(1+np.exp(-np.clip(a,-80,80)));pb=1/(1+np.exp(-np.clip(b,-80,80)))
data=dict(runtime=ort.__version__,images=len(cases),threads=4,runs=runs,max_logit_delta=float(np.max(abs(a-b))),
          max_probability_delta=float(np.max(abs(pa-pb))),mean_probability_delta=float(np.mean(abs(pa-pb))),
          threshold035_changes=int(np.count_nonzero((pa>=.35)!=(pb>=.35))),
          source_sha256=bench.read(pathlib.Path(args.fixed).with_suffix('.json'))['source_sha256'])
print(json.dumps(data,ensure_ascii=False,indent=2),flush=True)
assert data['max_probability_delta']<.0001 and data['threshold035_changes']==0
