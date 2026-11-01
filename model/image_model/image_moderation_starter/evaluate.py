"""Report 4-class test precision/recall and confusion matrix."""
from pathlib import Path
from PIL import Image
from sklearn.metrics import classification_report, ConfusionMatrixDisplay, confusion_matrix
from torchvision import datasets
from predict import classify, load_model
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

BASE=Path(__file__).resolve().parent
OUT=BASE/'evaluation'


def main():
    data=datasets.ImageFolder(BASE/'data'/'test')
    model,classes=load_model()
    if data.classes!=classes:
        raise ValueError(f'Class mismatch: {data.classes} != {classes}')
    actual=[]
    pred=[]
    for path,y in data.samples:
        scores=classify(path,model,classes)
        actual.append(y)
        pred.append(classes.index(max(scores,key=scores.get)))
    print(classification_report(actual,pred,labels=list(range(len(classes))),target_names=classes,zero_division=0))
    cm=confusion_matrix(actual,pred,labels=list(range(len(classes))))
    OUT.mkdir(exist_ok=True)
    disp=ConfusionMatrixDisplay(confusion_matrix=cm,display_labels=classes)
    disp.plot(cmap='Blues',xticks_rotation=25)
    plt.tight_layout()
    plt.savefig(OUT/'confusion_matrix.png',dpi=160)
    print('Saved',OUT/'confusion_matrix.png')

if __name__=='__main__':
    main()
