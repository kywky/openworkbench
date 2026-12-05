"""Presentation-only normalization for explicitly listed UI files, not business/Core code."""
from pathlib import Path
import re

ROOT=Path('/root/workspace/openworkbench')
FILES=['MainActivity.kt','SettingsScreens.kt','AssistantPanels.kt','WorkbenchDialogs.kt','WorkbenchFormSheet.kt','DeepSearchReview.kt','ModelCatalogSelection.kt','AgentScreens.kt','RuntimeWorkbenchPanel.kt','CompactFailureCard.kt','AssistantPromptSheet.kt','RuntimeArtifactViewer.kt','RepositoryScreens.kt','CommitDetails.kt']

def closing(s, start):
    depth=0; i=start; quoted=False; triple=False; escaped=False
    while i<len(s):
        if triple:
            if s.startswith('"""',i): triple=False; i+=3; continue
        elif quoted:
            if escaped: escaped=False
            elif s[i]=='\\': escaped=True
            elif s[i]=='"': quoted=False
        else:
            if s.startswith('"""',i): triple=True; i+=3; continue
            if s[i]=='"': quoted=True
            elif s[i]=='(': depth+=1
            elif s[i]==')':
                depth-=1
                if depth==0:return i
        i+=1
    raise ValueError('Unbalanced UI call')

def arguments(s):
    out=[]; start=0; levels=[0,0,0]; quoted=False; escaped=False
    for i,c in enumerate(s):
        if quoted:
            if escaped:escaped=False
            elif c=='\\':escaped=True
            elif c=='"':quoted=False
        elif c=='"':quoted=True
        elif c in '([{':levels['([{'.index(c)]+=1
        elif c in ')]}':levels[')]}'.index(c)]-=1
        elif c==',' and levels==[0,0,0]:out.append(s[start:i]);start=i+1
    out.append(s[start:]);return out

def normalize(s):
    # Shape changes are visual; the hit areas and height limits are deliberately not normalized.
    s=re.sub(r'RoundedCornerShape\([^\n]*?\)', 'UiDesign.shape', s)
    for match in list(re.finditer(r'(?<![\w.])(OutlinedButton|FilledTonalButton|TextButton|Button)\(',s))[::-1]:
        end=closing(s,match.end()-1)
        args=arguments(s[match.end():end])
        args=[a for a in args if not re.match(r'\s*(shape|colors|border|elevation)\s*=',a)]
        kind='UiPrimaryButton' if match.group(1)=='Button' else 'UiSecondaryButton'
        s=s[:match.start()]+kind+'('+','.join(args)+')'+s[end+1:]
    # BorderStroke parameters only, retaining all other parameters and outer closing parentheses.
    for match in list(re.finditer(r'\bborder\s*=\s*BorderStroke\(',s))[::-1]:
        end=closing(s,match.end()-1)+1; left=match.start()
        while left>0 and s[left-1].isspace():left-=1
        if left>0 and s[left-1]==',':left-=1
        else:
            while end<len(s) and s[end].isspace():end+=1
            if end<len(s) and s[end]==',':end+=1
        s=s[:left]+s[end:]
    for match in list(re.finditer(r'\bHorizontalDivider\(',s))[::-1]:
        end=closing(s,match.end()-1)
        s=s[:match.start()]+'Spacer(Modifier.height(UiDesign.medium))'+s[end+1:]
    # Only padding and spacing call bodies, never control sizes or backend values.
    spacing={2:4,3:4,5:4,6:8,7:8,10:8,12:16,14:16,15:16,18:16,20:24}
    for match in list(re.finditer(r'(?:\.padding|PaddingValues|\.spacedBy)\(',s))[::-1]:
        end=closing(s,match.end()-1); body=s[match.end():end]
        body=re.sub(r'\b(2|3|5|6|7|10|12|14|15|18|20)\.dp\b',lambda m:str(spacing[int(m.group(1))])+'.dp',body)
        s=s[:match.end()]+body+s[end:]
    for match in list(re.finditer(r'\bLazyColumn\(',s))[::-1]:
        end=closing(s,match.end()-1); body=s[match.end():end]
        body=re.sub(r'(verticalArrangement\s*=\s*Arrangement\.spacedBy)\([^)]*\)',r'\1(UiDesign.cardGap)',body)
        s=s[:match.end()]+body+s[end:]
    return s

for name in FILES:
    path=ROOT/'app/src/main/java/dev/openworkbench/android'/name
    assert path.resolve().is_relative_to(ROOT)
    old=path.read_text(encoding='utf-8');new=normalize(old)
    if new!=old:path.write_text(new,encoding='utf-8')
    print(name, 'normalized' if new!=old else 'unchanged')
