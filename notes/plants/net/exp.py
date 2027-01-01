import torch,numpy as np,cv2,time,os
from net import Net
n=Net();n.load_state_dict(torch.load('n2.pt'));n.eval();x=torch.randn(1,3,1216,1632)
torch.onnx.export(n,x,'needle.onnx',opset_version=12,dynamo=False,input_names=['x'],output_names=['y'])
d=cv2.dnn.readNetFromONNX('needle.onnx');a=x.numpy();d.setInput(a);t=time.time();y=d.forward();t1=time.time()-t
with torch.inference_mode(): t=time.time();z=n(x).numpy();t2=time.time()-t
print('大きさ KB',os.path.getsize('needle.onnx')//1024,'OpenCV との差の最大',np.abs(y-z).max(),'OpenCV %.2f s torch %.2f s'%(t1,t2),cv2.__version__)
