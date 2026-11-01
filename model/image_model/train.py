"""Cross-platform MobileNetV3-Small transfer learning for 4 image types."""
import argparse
from pathlib import Path
import torch
from torch import nn
from torch.utils.data import DataLoader
from torchvision import datasets, transforms
from torchvision.models import mobilenet_v3_small, MobileNet_V3_Small_Weights

BASE = Path(__file__).resolve().parent
DATA = BASE / 'data'
OUT = BASE / 'checkpoints' / 'image_model.pt'
MEAN = [.485,.456,.406]
STD = [.229,.224,.225]


def device_choice():
    if torch.cuda.is_available():
        return torch.device('cuda')
    if hasattr(torch.backends, 'mps') and torch.backends.mps.is_available():
        return torch.device('mps')
    return torch.device('cpu')


def make_transforms():
    prep = [transforms.Resize(256), transforms.CenterCrop(224)]
    norm = [transforms.ToTensor(), transforms.Normalize(MEAN, STD)]
    return transforms.Compose(prep + [transforms.ColorJitter(brightness=.12, contrast=.12)] + norm), transforms.Compose(prep + norm)


def evaluate(model, loader, lossfn, device):
    model.eval()
    total_loss, right, count = 0,0,0
    with torch.inference_mode():
        for x,y in loader:
            x,y=x.to(device),y.to(device)
            output=model(x)
            total_loss+=lossfn(output,y).item()*len(y)
            right+=(output.argmax(1)==y).sum().item()
            count+=len(y)
    return total_loss/count, right/count


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--epochs',type=int,default=10)
    parser.add_argument('--batch',type=int,default=16)
    args=parser.parse_args()
    torch.manual_seed(42)
    train_tf,val_tf=make_transforms()
    train_set=datasets.ImageFolder(DATA/'train',transform=train_tf)
    val_set=datasets.ImageFolder(DATA/'val',transform=val_tf)
    if train_set.class_to_idx != val_set.class_to_idx or len(train_set.classes) != 4:
        raise ValueError('Expected the same four class folders in train and val.')
    tr=DataLoader(train_set,batch_size=args.batch,shuffle=True,num_workers=0)
    va=DataLoader(val_set,batch_size=args.batch,shuffle=False,num_workers=0)
    print('Class order:', train_set.classes)
    device=device_choice()
    print('Training on:',device)
    model=mobilenet_v3_small(weights=MobileNet_V3_Small_Weights.DEFAULT)
    for p in model.features.parameters():
        p.requires_grad=False
    model.classifier[-1]=nn.Linear(model.classifier[-1].in_features,4)
    model=model.to(device)
    lossfn=nn.CrossEntropyLoss()
    optimizer=torch.optim.AdamW(filter(lambda p:p.requires_grad,model.parameters()), lr=.001)
    OUT.parent.mkdir(parents=True,exist_ok=True)
    best=-1
    for epoch in range(1,args.epochs+1):
        model.train()
        loss_total=0
        for x,y in tr:
            x,y=x.to(device),y.to(device)
            optimizer.zero_grad()
            logits=model(x)
            loss=lossfn(logits,y)
            loss.backward()
            optimizer.step()
            loss_total+=loss.item()*len(y)
        val_loss,val_acc=evaluate(model,va,lossfn,device)
        print(f'Epoch {epoch:02d} train_loss={loss_total/len(train_set):.3f} val_loss={val_loss:.3f} val_acc={val_acc:.3f}')
        if val_acc>best:
            best=val_acc
            # State dict saved as CPU tensors, platform agnostic.
            state={k:v.detach().cpu() for k,v in model.state_dict().items()}
            torch.save({'state_dict':state,'classes':train_set.classes,
                        'model_type':'mobilenet_v3_small','version':'image-v1'},OUT)
    print('Best validation accuracy:',round(best,3))
    print('Checkpoint:', OUT)

if __name__ == '__main__':
    main()
