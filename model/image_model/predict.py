"""Run inference on any PNG or JPG, CPU/MPS/CUDA compatible."""
import argparse
from pathlib import Path
import torch
from torch import nn
from PIL import Image, ImageOps
from torchvision import transforms
from torchvision.models import mobilenet_v3_small

BASE=Path(__file__).resolve().parent
CKPT=BASE/'checkpoints'/'image_model.pt'
TRANSFORM=transforms.Compose([
    transforms.Resize(256),transforms.CenterCrop(224),
    transforms.ToTensor(),transforms.Normalize([.485,.456,.406],[.229,.224,.225])
])


def get_optimal_device() -> torch.device:
    if torch.cuda.is_available():
        return torch.device("cuda")
    if hasattr(torch.backends, "mps") and torch.backends.mps.is_available():
        return torch.device("mps")
    return torch.device("cpu")


def load_model(checkpoint=CKPT):
    device = get_optimal_device()
    pkg=torch.load(checkpoint, map_location=device, weights_only=True)
    classes=pkg['classes']
    model=mobilenet_v3_small(weights=None)
    model.classifier[-1]=nn.Linear(model.classifier[-1].in_features,len(classes))
    model.load_state_dict(pkg['state_dict'])
    model.to(device)
    model.eval()
    return model,classes


def classify(image_path,model=None,classes=None):
    if model is None:
        model,classes=load_model()
    device = next(model.parameters()).device if hasattr(model, 'parameters') else torch.device("cpu")
    with Image.open(image_path) as im:
        img=ImageOps.exif_transpose(im).convert('RGB')
        tensor=TRANSFORM(img).unsqueeze(0).to(device)
    with torch.inference_mode():
        probabilities=torch.softmax(model(tensor),dim=1)[0].tolist()
    return dict(zip(classes,probabilities))


def main():
    p=argparse.ArgumentParser()
    p.add_argument('image',help='Path to a PNG or JPG')
    args=p.parse_args()
    scores=classify(Path(args.image))
    for cls,score in sorted(scores.items(),key=lambda x:-x[1]):
        print(f'{cls:14} {score:.4f}')

if __name__=='__main__':
    main()
